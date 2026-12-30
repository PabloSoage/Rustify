// core_engine/src/codes.rs
//
// QR codes: drawn, and read from a picture, wherever it came from: a phone's camera or a screenshot somebody sent.

/// What the codes in a grey picture say. `luma` is its rows one after another, a byte per pixel.
pub fn read(width: usize, height: usize, luma: &[u8]) -> Vec<String> {
    if width == 0 || height == 0 || width.checked_mul(height).is_none_or(|n| n > luma.len()) {
        return Vec::new();
    }
    let mut picture = rqrr::PreparedImage::prepare_from_greyscale(width, height, |x, y| luma[y * width + x]);
    picture.detect_grids().iter().filter_map(|code| code.decode().ok()).map(|(_, text)| text).collect()
}

/// `text` as a code, a row of ones and zeros a line. None when it is too long for one.
pub fn drawn(text: &str) -> Vec<String> {
    let Ok(qr) = qrcodegen::QrCode::encode_text(text, qrcodegen::QrCodeEcc::Medium) else { return Vec::new() };
    (0..qr.size()).map(|y| (0..qr.size()).map(|x| if qr.get_module(x, y) { '1' } else { '0' }).collect()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Drawn as the app draws it, with its margin, `scale` pixels a square and dimmed as a screen seen by a camera.
    fn seen(text: &str, scale: usize) -> (usize, Vec<u8>) {
        let drawn = super::drawn(text);
        let side = (drawn.len() + 8) * scale;
        let at = |i: usize| (i / scale).checked_sub(4).filter(|n| *n < drawn.len());
        let dark = |x, y| matches!((at(x), at(y)), (Some(x), Some(y)) if drawn[y].as_bytes()[x] == b'1');
        (side, (0..side * side).map(|i| if dark(i % side, i / side) { 60 } else { 190 }).collect())
    }

    #[test]
    fn a_friends_code_is_read_back() {
        let link = format!("https://pablosoage.github.io/Rustify/friend/#k={}&n=Ana%20%26%20c%C3%ADa&r=wss%3A%2F%2Frelay.example", "ab".repeat(32));
        for scale in [3, 6] {
            let (side, luma) = seen(&link, scale);
            assert_eq!(read(side, side, &luma), std::slice::from_ref(&link));
        }
    }

    #[test]
    fn what_is_no_picture_says_nothing() {
        assert!(read(0, 0, &[]).is_empty() && read(100, 100, &[0; 50]).is_empty() && read(usize::MAX, 2, &[0; 50]).is_empty());
        assert!(read(64, 64, &[128; 64 * 64]).is_empty());
    }
}
