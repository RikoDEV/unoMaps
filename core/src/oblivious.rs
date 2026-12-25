//! Oblivious HTTP (RFC 9458), the phone's side: a request is sealed for the server it is meant for and handed to a
//! relay someone else runs. The relay sees who sent it but not what it says; the server sees what but not who.

use std::io::Cursor;
use std::sync::Mutex;

use ohttp::{ClientRequest, ClientResponse};
use sha2::{Digest, Sha256};

use crate::phone::PhoneError;

#[derive(uniffi::Object)]
pub struct Sealed {
    request: Vec<u8>,
    opener: Mutex<Option<ClientResponse>>,
}

#[derive(uniffi::Record)]
pub struct Opened {
    pub status: u16,
    pub body: Vec<u8>,
}

/// Requests and answers are filled out to whole blocks before sealing, so that their sizes say little: a report, a
/// vote and a question about an area all look alike. Zeros after a binary HTTP message are padding (RFC 9292, 3.8).
pub const REQUEST_BLOCK: usize = 2 * 1024;
pub const ANSWER_BLOCK: usize = 8 * 1024;

pub fn pad(message: &mut Vec<u8>, block: usize) {
    message.resize(message.len().div_ceil(block).max(1) * block, 0);
}

fn bad<T>(_: T) -> PhoneError {
    PhoneError::BadData
}

/// To compare a server's key with one the app was given out of band, so that a relay cannot put its own in place.
#[uniffi::export]
pub fn key_fingerprint(key_config: Vec<u8>) -> String {
    Sha256::digest(key_config).iter().map(|b| format!("{b:02x}")).collect()
}

#[uniffi::export]
impl Sealed {
    /// `path` includes the query. An empty body sends none.
    #[uniffi::constructor]
    pub fn new(
        key_config: Vec<u8>,
        method: String,
        path: String,
        content_type: String,
        body: Vec<u8>,
    ) -> Result<Self, PhoneError> {
        let mut message = bhttp::Message::request(
            method.into_bytes(),
            b"https".to_vec(),
            b"unomaps".to_vec(),
            path.into_bytes(),
        );
        if !body.is_empty() {
            message.put_header("content-type", content_type);
            message.write_content(&body);
        }
        let mut plain = Vec::new();
        message.write_bhttp(bhttp::Mode::KnownLength, &mut plain).map_err(bad)?;
        pad(&mut plain, REQUEST_BLOCK);
        let (request, opener) =
            ClientRequest::from_encoded_config(&key_config).map_err(bad)?.encapsulate(&plain).map_err(bad)?;
        Ok(Sealed { request, opener: Mutex::new(Some(opener)) })
    }

    /// What to post to the relay, as `message/ohttp-req`.
    pub fn request(&self) -> Vec<u8> {
        self.request.clone()
    }

    pub fn open(&self, response: Vec<u8>) -> Result<Opened, PhoneError> {
        let opener = self.opener.lock().map_err(bad)?.take().ok_or(PhoneError::BadData)?;
        let plain = opener.decapsulate(&response).map_err(bad)?;
        let message = bhttp::Message::read_bhttp(&mut Cursor::new(&plain[..])).map_err(bad)?;
        let status = message.control().status().ok_or(PhoneError::BadData)?.code();
        Ok(Opened { status, body: message.content().to_vec() })
    }
}
