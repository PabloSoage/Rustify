//! A visualiser: waves crossing in the colour of the chord, that swell with each beat.

use rustify_plugin::Moment;

rustify_plugin::plugin!(
    r#"{"api":1,"id":"rustify.example.plasma","version":"1.0","name":"Plasma","description":"Waves crossing in the colour of the chord, that swell with each beat.","kinds":["visual"]}"#,
    visual = draw,
);

/// A turn of the circle in 256 steps: a sine for each pixel would be too slow for an old phone.
fn waves() -> [f32; 256] {
    std::array::from_fn(|i| (i as f32 * std::f32::consts::TAU / 256.0).sin())
}

fn draw(m: Moment) -> Vec<u8> {
    let wave = waves();
    let at = |x: f32| wave[(x * 40.7) as i32 as usize & 255];
    let t = m.ms as f32 / 1000.0;
    let (w, h) = (m.width as f32, m.height as f32);
    let near = 9.0 - 2.5 * m.beat;
    let bright = 0.35 + 0.65 * m.level;
    // What only depends on the column, once.
    let columns: Vec<(f32, f32)> = (0..m.width).map(|x| (x as f32 - w / 2.0) / h * near).map(|x| (x, at(x + t))).collect();
    let mut out = Vec::with_capacity((m.width * m.height * 4) as usize);
    for y in 0..m.height {
        let y = (y as f32 / h - 0.5) * near;
        let row = at(y * 0.8 - t * 0.7);
        for &(x, column) in &columns {
            let v = (column + row + at((x + y) * 0.6 + t * 1.3) + at((x * x + y * y) * 0.12 - t * 2.0)) * 0.25;
            let light = (0.5 + 0.5 * v) * bright;
            let white = (v - 0.55).max(0.0) * 1.8 * (0.4 + m.beat);
            for colour in [m.red, m.green, m.blue] {
                out.push(((colour * light + white).clamp(0.0, 1.0) * 255.0) as u8);
            }
            out.push(255);
        }
    }
    out
}
