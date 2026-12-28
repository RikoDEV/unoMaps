//! Fixed cameras and average-speed sections, as the importer writes them and the node serves them.

use serde::{Deserialize, Serialize};

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Camera {
    pub id: String,
    pub red_light: bool,
    pub lat: f64,
    pub lon: f64,
    /// Direction of the traffic it watches. Unknown means both.
    pub bearing: Option<f64>,
    pub limit: Option<u32>,
    /// How many drivers have lately reported a camera here.
    #[serde(default)]
    pub reports: usize,
    /// The authority's own list has none here: gone, or newer than the list.
    #[serde(default)]
    pub doubtful: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Section {
    pub id: String,
    pub limit: Option<u32>,
    /// Metres along the road.
    pub length: f64,
    /// The road from the entry camera to the exit camera, as [lat, lon].
    pub shape: Vec<[f64; 2]>,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
pub struct Cameras {
    pub cameras: Vec<Camera>,
    pub sections: Vec<Section>,
}
