// core_engine/src/spotify/mod.rs
//
// Spotify plugin module: complete metadata provider with auth, user library,
// albums, artists, playlists, tracks, search, and browse functionality.

pub mod client;
mod gql_parse;
mod web_player;
pub mod models;
pub mod user;
pub mod album;
pub mod analysis;
pub mod artist;
pub mod playlist;
pub mod playlist_edit;
pub mod track;
pub mod search;
pub mod browse;
pub mod canvas;
pub mod described;
pub mod proto;
pub mod lyrics;
pub mod credits;
pub mod following;
pub mod library_folders;
pub mod about;
