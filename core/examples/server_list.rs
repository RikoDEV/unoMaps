//! Signs the list of servers the app offers.
//!
//!     cargo run -p unomaps-core --example server_list -- new-key list.secret
//!     cargo run -p unomaps-core --example server_list -- sign list.secret servers.json > servers.signed.json

use std::io::Write;

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.iter().map(String::as_str).collect::<Vec<_>>()[..] {
        ["new-key", file] => {
            let (secret, public) = unomaps_core::revocation::new_key();
            // Never over a key that is there already.
            std::fs::OpenOptions::new().write(true).create_new(true).open(file)?.write_all(secret.as_bytes())?;
            println!("{public}");
        }
        ["sign", secret, list] => {
            let list = std::fs::read_to_string(list)?;
            serde_json::from_str::<serde_json::Value>(&list)?;
            let signed = unomaps_core::directory::sign_server_list(&std::fs::read_to_string(secret)?, &list);
            println!("{}", signed.ok_or("not a signing key")?);
        }
        _ => return Err("new-key <secret file>, or sign <secret file> <list.json>".into()),
    }
    Ok(())
}
