//! Writes drivers' speeds into Valhalla's live-traffic file, so that routes and arrival times take them into
//! account. The file is made empty by `valhalla_build_extract --with-traffic`; Valhalla maps it into memory, so a
//! change written here counts at once.
//!
//! It is a tar with one entry per map tile: a 32-byte header (tile id, last update, number of directed edges,
//! version), then eight bytes of speed for each edge.

use std::collections::{HashMap, HashSet};
use std::fs::{File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::Path;

const VERSION: u32 = 3;
const HEADER: u64 = 32;
const BLOCK: u64 = 512;

pub struct LiveTraffic {
    file: File,
    /// By tile: where its speeds start, and how many edges it has.
    tiles: HashMap<u64, (u64, u32)>,
    /// Edges written last time, to be cleared once nothing is known of them any more.
    written: HashSet<u64>,
}

/// The eight bytes for an edge driven at `kmh` along its whole length, "free" being its usual speed.
fn speed(kmh: u32, free: u32) -> u64 {
    // Speeds are held in steps of 2 km/h, and zero means the road is closed: a standstill is kept just above it.
    let coded = u64::from((kmh / 2).clamp(1, 126));
    // 1 is free flowing and 63 standing still; 0 would mean unknown.
    let congestion = u64::from(63 - (kmh.min(free) * 62 / free.max(1)));
    // Overall, then the first of three parts; the first breakpoint at 255 says that part is the whole edge.
    coded | coded << 7 | 255 << 28 | congestion << 44
}

impl LiveTraffic {
    pub fn open(path: &Path) -> anyhow::Result<Self> {
        let mut file = OpenOptions::new().read(true).write(true).open(path)?;
        let length = file.metadata()?.len();
        let (mut tiles, mut at) = (HashMap::new(), 0);
        while at + BLOCK <= length {
            let mut entry = [0u8; BLOCK as usize];
            file.seek(SeekFrom::Start(at))?;
            file.read_exact(&mut entry)?;
            // Two empty blocks end a tar.
            if entry[0] == 0 {
                break;
            }
            let name = String::from_utf8_lossy(&entry[..100]);
            let size = std::str::from_utf8(&entry[124..136])?.trim_matches(['\0', ' ']);
            let size = u64::from_str_radix(size, 8)?;
            let data = at + BLOCK;
            if name.trim_end_matches('\0').ends_with(".gph") && size >= HEADER {
                let mut header = [0u8; HEADER as usize];
                file.seek(SeekFrom::Start(data))?;
                file.read_exact(&mut header)?;
                let number = |from: usize| u32::from_le_bytes(header[from..from + 4].try_into().expect("four bytes"));
                let tile = u64::from_le_bytes(header[..8].try_into().expect("eight bytes"));
                let (edges, version) = (number(16), number(20));
                anyhow::ensure!(version == VERSION, "a traffic file of version {version}, not {VERSION}");
                anyhow::ensure!(HEADER + u64::from(edges) * 8 <= size, "a tile shorter than its edges");
                tiles.insert(tile, (data + HEADER, edges));
            }
            at = data + size.div_ceil(BLOCK) * BLOCK;
        }
        anyhow::ensure!(!tiles.is_empty(), "no tiles in {}", path.display());
        // Whatever an earlier run left there is old news, and nothing else would ever take it out.
        for &(start, edges) in tiles.values() {
            file.seek(SeekFrom::Start(start))?;
            file.write_all(&vec![0; edges as usize * 8])?;
        }
        Ok(LiveTraffic { file, tiles, written: HashSet::new() })
    }

    fn put(&mut self, edge: u64, value: u64) -> std::io::Result<bool> {
        // A Valhalla edge id: 3 bits of level, 22 of tile, then the edge's place in the tile.
        let (tile, index) = (edge & 0x1ff_ffff, (edge >> 25) & 0x1f_ffff);
        let Some(&(start, edges)) = self.tiles.get(&tile) else { return Ok(false) };
        if index >= u64::from(edges) {
            return Ok(false);
        }
        self.file.seek(SeekFrom::Start(start + index * 8))?;
        self.file.write_all(&value.to_le_bytes())?;
        Ok(true)
    }

    /// Makes the file say exactly this: (edge id, km/h, usual km/h). Returns how many edges it holds a speed for.
    pub fn write(&mut self, speeds: &[(u64, u32, u32)]) -> std::io::Result<usize> {
        let mut now = HashSet::new();
        for &(edge, kmh, free) in speeds {
            if self.put(edge, speed(kmh, free))? {
                now.insert(edge);
            }
        }
        let gone: Vec<u64> = self.written.difference(&now).copied().collect();
        for edge in gone {
            self.put(edge, 0)?;
        }
        self.written = now;
        Ok(self.written.len())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(name: &str, data: &[u8]) -> Vec<u8> {
        let mut block = vec![0u8; 512];
        block[..name.len()].copy_from_slice(name.as_bytes());
        block[124..135].copy_from_slice(format!("{:011o}", data.len()).as_bytes());
        block.extend_from_slice(data);
        block.resize(block.len().div_ceil(512) * 512, 0);
        block
    }

    #[test]
    fn speeds_go_to_their_edge_and_are_cleared_again() {
        // Tile 5 of level 2, with four edges.
        let tile: u64 = 2 | 5 << 3;
        let mut data = Vec::new();
        data.extend(tile.to_le_bytes());
        data.extend(0u64.to_le_bytes());
        data.extend([4u32, VERSION, 0, 0].iter().flat_map(|n| n.to_le_bytes()));
        // As an earlier run might have left it.
        data.extend([0x55u8; 32]);
        let mut tar = entry("index.bin", &[1, 2, 3]);
        tar.extend(entry("2/000/000/005.gph", &data));
        tar.extend([0u8; 1024]);
        let path = std::env::temp_dir().join(format!("live-{}.tar", std::process::id()));
        std::fs::write(&path, &tar).unwrap();

        let mut live = LiveTraffic::open(&path).unwrap();
        let edge = |index: u64| tile | index << 25;
        // An edge the tile does not have, and a tile the file does not have, are passed over.
        assert_eq!(live.write(&[(edge(2), 30, 60), (edge(9), 30, 60), (7 | 9 << 3, 30, 60)]).unwrap(), 1);
        let read = |index: usize| {
            let bytes = std::fs::read(&path).unwrap();
            // The index entry takes two blocks, then this one's name block and header.
            let at = 1024 + 512 + 32 + index * 8;
            u64::from_le_bytes(bytes[at..at + 8].try_into().unwrap())
        };
        let value = read(2);
        assert_eq!((value & 0x7f, (value >> 7) & 0x7f, (value >> 28) & 0xff), (15, 15, 255));
        assert_eq!((value >> 44) & 0x3f, 32);
        assert_eq!(read(1), 0);
        assert_eq!(read(3), 0);
        live.write(&[]).unwrap();
        assert_eq!(read(2), 0);
        let _ = std::fs::remove_file(path);
    }
}
