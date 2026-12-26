// core_engine/src/color.rs
//
// The colour of a cover, as the interface can wear it: the one that stands out in it, light enough to
// be read on a dark background.

/// Hue in [0, 6), saturation and value in [0, 1].
fn hsv([r, g, b]: [f32; 3]) -> (f32, f32, f32) {
    let (high, low) = (r.max(g).max(b), r.min(g).min(b));
    let span = high - low;
    if span <= f32::EPSILON {
        return (0.0, 0.0, high);
    }
    let hue = if high == r {
        ((g - b) / span).rem_euclid(6.0)
    } else if high == g {
        (b - r) / span + 2.0
    } else {
        (r - g) / span + 4.0
    };
    (hue, span / high, high)
}

fn luminance(rgb: [f32; 3]) -> f32 {
    let [r, g, b] = rgb.map(|c| if c <= 0.04045 { c / 12.92 } else { ((c + 0.055) / 1.055).powf(2.4) });
    0.2126 * r + 0.7152 * g + 0.0722 * b
}

const HUES: usize = 24;
/// 6:1 on the interface's #121212: what small text asks for, and some to spare.
const LIGHT: f32 = 6.0 * (0.006 + 0.05) - 0.05;

/// The colour of `pixels` (0xAARRGGBB, as the platforms give them), or `None` for a grey cover.
pub fn accent(pixels: &[i32]) -> Option<i32> {
    let mut hues = [(0f32, [0f32; 3]); HUES];
    let mut coloured = 0f32;
    for pixel in pixels {
        let rgb = [16, 8, 0].map(|shift| (pixel >> shift & 0xFF) as f32 / 255.0);
        let (hue, saturation, value) = hsv(rgb);
        // Dark and washed out pixels say little about the colour, however many they are.
        let weight = saturation * saturation * value;
        if saturation < 0.2 || value < 0.2 {
            continue;
        }
        coloured += weight;
        let slot = &mut hues[(hue / 6.0 * HUES as f32) as usize % HUES];
        slot.0 += weight;
        for (sum, c) in slot.1.iter_mut().zip(rgb) {
            *sum += c * weight;
        }
    }
    if coloured <= pixels.len() as f32 * 0.01 {
        return None;
    }
    let (weight, sum) = hues.iter().copied().max_by(|a, b| a.0.total_cmp(&b.0))?;
    let mut rgb = sum.map(|c| c / weight);
    // As bright as its hue allows first, which keeps it vivid; then towards white until it reads.
    let high = rgb.iter().copied().fold(0f32, f32::max);
    if luminance(rgb) < LIGHT {
        rgb = rgb.map(|c| c / high.max(0.01));
    }
    while luminance(rgb) < LIGHT {
        rgb = rgb.map(|c| c + (1.0 - c) * 0.08);
    }
    let [r, g, b] = rgb.map(|c| (c * 255.0).round() as i32);
    Some(0xFF << 24 | r << 16 | g << 8 | b)
}

#[cfg(test)]
mod tests {
    use super::*;

    const fn rgb(hex: u32) -> i32 {
        (0xFF00_0000 | hex) as i32
    }

    fn channels(c: i32) -> [i32; 3] {
        [c >> 16 & 0xFF, c >> 8 & 0xFF, c & 0xFF]
    }

    #[test]
    fn the_colour_that_stands_out_wins_over_the_background() {
        let mut cover = vec![rgb(0x101010); 400];
        cover.extend([rgb(0xE0B0A0); 100]);
        cover.extend([rgb(0xE02020); 76]);
        let [r, g, b] = channels(accent(&cover).unwrap());
        assert!(r > 200 && g < r && b < r, "{r} {g} {b}");
    }

    #[test]
    fn a_dark_blue_is_lifted_until_it_reads() {
        let found = accent(&[rgb(0x000060); 64]).unwrap();
        let [r, g, b] = channels(found);
        assert!(b == 255 && r == g && r > 60, "{r} {g} {b}");
        assert!(luminance([r, g, b].map(|c| c as f32 / 255.0)) >= LIGHT - 0.01);
    }

    #[test]
    fn a_grey_cover_has_none() {
        assert_eq!(accent(&[rgb(0x808080); 64]), None);
        assert_eq!(accent(&[]), None);
    }
}
