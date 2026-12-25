//! What the app, the node and the issuer must agree on: the report types, the signed messages, the anonymous
//! credentials and the rule that turns many reports of one event into one marker.

pub mod alerts;
pub mod cameras;
pub mod crypto;
pub mod directory;
pub mod geo;
pub mod merge;
pub mod message;
pub mod oblivious;
pub mod outside;
pub mod phone;
pub mod revocation;
pub mod section;
pub mod stamp;
pub mod traffic;
pub mod trip;
mod poland;
pub mod policy;
pub mod truck;

uniffi::setup_scaffolding!();
