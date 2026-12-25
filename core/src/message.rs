//! Reports and votes as they travel: the exact bytes that were signed, plus what proves the sender may send them.

use crate::stamp::Stamp;
use base64::{Engine, engine::general_purpose::STANDARD as B64};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::traffic::Probe;

/// Fixed types only: there is no free text anywhere, so nothing illegal or offensive can be posted.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    /// Takes the reports of hidden police that were once a kind of their own.
    #[serde(alias = "police_hidden")]
    Police,
    PoliceUnmarked,
    SpeedCamera,
    Crash,
    CrashMajor,
    CrashPileUp,
    StoppedCar,
    Object,
    Animal,
    Pothole,
    Ice,
    Fog,
    Flood,
    LaneBlocked,
    RoadClosed,
    Jam,
    Standstill,
    Drone,
    /// What only lorry drivers are told. A report of one adds a warning and never removes a mapped limit.
    LowBridge,
    WeightLimit,
    NoTrucks,
    ParkingFull,
    Inspection,
    /// Goes to a review queue, never onto the map.
    WrongLimit,
    NotOnMyRoad,
    MissingRoad,
}

/// The make of an unmarked police car, from a fixed list as everything else is.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
#[serde(rename_all = "snake_case")]
pub enum CarBrand {
    Bmw,
    Skoda,
    Volkswagen,
    Kia,
    Ford,
    Opel,
    Toyota,
    Hyundai,
    Cupra,
    Audi,
    Mercedes,
    Other,
}

/// Reports of the same group can be the same event.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Group {
    Police,
    Camera,
    Crash,
    Hazard(Kind),
    Works,
    Jam,
    Drone,
    Review,
}

impl Kind {
    pub fn group(self) -> Group {
        use Kind::*;
        match self {
            Police | PoliceUnmarked => Group::Police,
            SpeedCamera => Group::Camera,
            Crash | CrashMajor | CrashPileUp => Group::Crash,
            StoppedCar | Object | Animal | Pothole | Ice | Fog | Flood => Group::Hazard(self),
            LaneBlocked | RoadClosed => Group::Works,
            Jam | Standstill => Group::Jam,
            Drone => Group::Drone,
            LowBridge | WeightLimit | NoTrucks | ParkingFull | Inspection => Group::Hazard(self),
            WrongLimit | NotOnMyRoad | MissingRoad => Group::Review,
        }
    }

    /// Seconds a single report stays on the map.
    pub fn lifetime(self) -> u64 {
        use Kind::*;
        60 * match self {
            PoliceUnmarked | Drone => 10,
            Jam | Standstill => 15,
            Police | StoppedCar | Animal => 30,
            SpeedCamera | Crash | CrashMajor | CrashPileUp | Object | Fog | Inspection => 60,
            Ice | Flood | Pothole | ParkingFull => 120,
            LowBridge | WeightLimit | NoTrucks => 24 * 60,
            LaneBlocked => 4 * 60,
            RoadClosed => 12 * 60,
            WrongLimit | NotOnMyRoad | MissingRoad => 24 * 60,
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, uniffi::Record)]
pub struct Report {
    pub kind: Kind,
    pub lat: f64,
    pub lon: f64,
    /// The direction of travel the report is about, degrees from north.
    pub bearing: Option<f64>,
    /// A hash of the road's name (see `road_key`), so that no text travels.
    pub road: Option<String>,
    pub motorway: bool,
    /// Metres.
    pub accuracy: f64,
    /// Seconds since 1970.
    pub time: u64,
    /// Of an unmarked police car, where the driver could tell.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub brand: Option<CarBrand>,
    /// Of a wrong speed limit: the one the driver says the sign reads, in km/h, where they said.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub limit: Option<u16>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, uniffi::Record)]
pub struct Vote {
    pub report: String,
    /// Still there, or gone.
    pub yes: bool,
    pub time: u64,
    /// Neither: the driver went by where the report is and said nothing. `yes` is then meaningless.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    #[uniffi(default = false)]
    pub passed: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Body {
    Report(Report),
    Vote(Vote),
    Probe(Probe),
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Message {
    /// JSON of a `Body`, kept as the bytes that were signed.
    pub body: String,
    /// The day, in days since 1970, whose token and credential this spends.
    pub day: u32,
    /// One-time Ed25519 key.
    pub key: String,
    /// The issuer's blind signature on that key.
    pub token: String,
    pub randomizer: String,
    pub signature: String,
    /// One per phone and report, unrelated across reports.
    pub pseudonym: String,
    pub proof: String,
    /// On a report only, and not always.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub stamp: Option<Stamp>,
}

/// A message between phones and nodes: the same parts as `Message`, without spelling the binary ones out as text.
#[derive(Clone, PartialEq, prost::Message)]
pub struct Wire {
    #[prost(string, tag = "1")]
    pub body: String,
    #[prost(uint32, tag = "2")]
    pub day: u32,
    #[prost(bytes = "vec", tag = "3")]
    pub key: Vec<u8>,
    #[prost(bytes = "vec", tag = "4")]
    pub token: Vec<u8>,
    #[prost(bytes = "vec", tag = "5")]
    pub randomizer: Vec<u8>,
    #[prost(bytes = "vec", tag = "6")]
    pub signature: Vec<u8>,
    #[prost(bytes = "vec", tag = "7")]
    pub pseudonym: Vec<u8>,
    #[prost(bytes = "vec", tag = "8")]
    pub proof: Vec<u8>,
    #[prost(message, optional, tag = "9")]
    pub stamp: Option<Stamp>,
}

/// What a node sends another that asks for everything.
#[derive(Clone, PartialEq, prost::Message)]
pub struct Batch {
    #[prost(message, repeated, tag = "1")]
    pub messages: Vec<Wire>,
}

impl Message {
    pub fn to_wire(&self) -> Option<Wire> {
        let bytes = |text: &str| B64.decode(text).ok();
        Some(Wire {
            body: self.body.clone(),
            day: self.day,
            key: bytes(&self.key)?,
            token: bytes(&self.token)?,
            randomizer: bytes(&self.randomizer)?,
            signature: bytes(&self.signature)?,
            pseudonym: bytes(&self.pseudonym)?,
            proof: bytes(&self.proof)?,
            stamp: self.stamp.clone(),
        })
    }

    pub fn from_wire(wire: Wire) -> Message {
        Message {
            body: wire.body,
            day: wire.day,
            key: B64.encode(wire.key),
            token: B64.encode(wire.token),
            randomizer: B64.encode(wire.randomizer),
            signature: B64.encode(wire.signature),
            pseudonym: B64.encode(wire.pseudonym),
            proof: B64.encode(wire.proof),
            stamp: wire.stamp,
        }
    }

    pub fn encode(&self) -> Vec<u8> {
        self.to_wire().map(|w| prost::Message::encode_to_vec(&w)).unwrap_or_default()
    }

    pub fn decode(bytes: &[u8]) -> Option<Message> {
        <Wire as prost::Message>::decode(bytes).ok().map(Message::from_wire)
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

impl Message {
    pub fn id(&self) -> String {
        hex(&Sha256::digest([self.body.as_bytes(), self.key.as_bytes()].concat())[..16])
    }
}

/// What two phones hash to agree they are talking about the same road.
#[uniffi::export]
pub fn road_key(name: &str) -> String {
    hex(&Sha256::digest(name.trim().to_lowercase().as_bytes())[..8])
}
