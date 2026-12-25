//! The whole path: issuer, phone, node check. And what an attacker must not be able to do.

use unomaps_core::crypto::{IssueRequest, IssuerSecret, Reject, verify};
use unomaps_core::message::{Body, Kind, Message, Report, Vote};
use unomaps_core::phone::{Issuance, PhoneError, sign_report, sign_vote};

const DAY: u32 = 20_000;

fn wallet(issuer: &IssuerSecret) -> String {
    let issuance = Issuance::new(serde_json::to_string(&issuer.public).unwrap()).unwrap();
    let request: IssueRequest = serde_json::from_str(&issuance.request()).unwrap();
    let response = issuer.issue(&request).unwrap();
    issuance.finish(serde_json::to_string(&response).unwrap()).unwrap()
}

fn police() -> Report {
    Report {
        kind: Kind::Police,
        lat: 52.2,
        lon: 21.0,
        bearing: Some(90.0),
        road: None,
        motorway: false,
        accuracy: 8.0,
        time: DAY as u64 * 86_400,
        brand: None, limit: None,
    }
}

fn parse(text: &str) -> Message {
    serde_json::from_str(text).unwrap()
}

#[test]
fn reports_and_votes_verify_and_cannot_be_bent() {
    let issuer = IssuerSecret::generate(DAY);
    let phone = wallet(&issuer);
    let signed = sign_report(phone.clone(), police()).unwrap();
    let report = parse(&signed.message);
    assert!(matches!(verify(&report, &issuer.public), Ok(Body::Report(_))));

    let mut tampered = report.clone();
    tampered.body = tampered.body.replace("52.2", "52.3");
    assert_eq!(verify(&tampered, &issuer.public), Err(Reject::BadSignature));

    let rogue = IssuerSecret::generate(DAY);
    assert_eq!(verify(&report, &rogue.public), Err(Reject::BadToken));

    let vote = |wallet: String, yes: bool| {
        let body = Vote { report: signed.id.clone(), yes, time: DAY as u64 * 86_400 + 60, passed: false };
        let message = parse(&sign_vote(wallet, body).unwrap().message);
        assert!(verify(&message, &issuer.public).is_ok());
        message
    };
    // The author's pseudonym on their own report is the one their vote would carry: they cannot confirm it.
    let own = vote(signed.wallet.clone(), true);
    assert_eq!(own.pseudonym, report.pseudonym);
    let other = wallet(&issuer);
    let first = vote(other.clone(), true);
    assert_eq!(vote(other, false).pseudonym, first.pseudonym);
    assert_ne!(first.pseudonym, report.pseudonym);

    // A proof cannot be moved to another report.
    let mut moved = first.clone();
    moved.pseudonym = report.pseudonym.clone();
    assert_eq!(verify(&moved, &issuer.public), Err(Reject::BadProof));
}

#[test]
fn the_daily_budget_runs_out() {
    let issuer = IssuerSecret::generate(DAY);
    let mut phone = wallet(&issuer);
    for _ in 0..10 {
        phone = sign_report(phone, police()).unwrap().wallet;
    }
    assert!(matches!(sign_report(phone, police()), Err(PhoneError::NoTokens)));
}
