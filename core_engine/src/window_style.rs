//! The desktop window's frame in the app's colours.
//!
//! Compose for desktop draws inside a native window, and on Windows that window's title bar is the
//! system's light one above an app that is `#121212` everywhere else. DWM can paint it instead of
//! the window being made undecorated and given a hand-drawn bar: snapping, the shadow, the
//! maximise flyout and dragging between screens all stay the system's.
//!
//! Linux and macOS draw nothing here: their frames come from the window manager and follow the
//! system's dark theme already.

/// The title's text, white.
#[cfg(windows)]
const TEXT: u32 = 0x00FF_FFFF;

/// Gives the window `hwnd` a dark frame, its title bar in `rgb`: what the app shows right under it. Returns whether DWM took it: Windows 10 before 20H1 knows
/// none of these attributes and keeps its frame, which is not an error worth more than a log line.
#[cfg(windows)]
pub fn frame(hwnd: isize, rgb: u32) -> bool {
    use windows_sys::Win32::Graphics::Dwm::{
        DwmSetWindowAttribute, DWMWA_CAPTION_COLOR, DWMWA_TEXT_COLOR, DWMWA_USE_IMMERSIVE_DARK_MODE,
    };
    if hwnd == 0 {
        return false;
    }
    let set = |attribute: u32, value: u32| -> bool {
        // SAFETY: `hwnd` is the caller's live top-level window and `value` outlives the call, which
        // reads exactly `size_of::<u32>()` bytes from it.
        unsafe {
            DwmSetWindowAttribute(
                hwnd as _,
                attribute,
                &value as *const u32 as *const core::ffi::c_void,
                core::mem::size_of::<u32>() as u32,
            ) >= 0
        }
    };
    // Dark mode first (Windows 10 20H1 and later): it darkens the buttons too. The colours after it
    // (Windows 11) match the bar to the app exactly; on Windows 10 they fail and dark mode stays.
    let dark = set(DWMWA_USE_IMMERSIVE_DARK_MODE as u32, 1);
    let caption = set(DWMWA_CAPTION_COLOR as u32, bgr(rgb));
    set(DWMWA_TEXT_COLOR as u32, TEXT);
    dark || caption
}

/// `0xRRGGBB` as DWM wants a colour: `0x00BBGGRR`.
#[cfg(windows)]
fn bgr(rgb: u32) -> u32 {
    rgb.swap_bytes() >> 8
}

#[cfg(all(test, windows))]
#[test]
fn a_colour_is_turned_round_for_dwm() {
    assert_eq!(bgr(0xFF1D_B954), 0x0054_B91D);
}

#[cfg(not(windows))]
pub fn frame(_hwnd: isize, _rgb: u32) -> bool {
    false
}

/// Registers an explicit Windows AppUserModelID for this process and writes its `DisplayName` and
/// optional `IconUri` under `HKCU\Software\Classes\AppUserModelId\<aumid>` so Windows 11's System
/// Media Transport Controls (SMTC) overlay displays the app name and icon instead of "Unknown app".
/// Call before creating the main window or starting media controls. No-op outside Windows.
#[cfg(windows)]
pub fn register_app_identity(aumid: &str, display_name: &str, icon_path: Option<&str>) -> bool {
    use windows_sys::Win32::Foundation::ERROR_SUCCESS;
    use windows_sys::Win32::System::Registry::{
        RegCloseKey, RegCreateKeyW, RegSetValueExW, HKEY, HKEY_CURRENT_USER, REG_SZ,
    };
    use windows_sys::Win32::UI::Shell::SetCurrentProcessExplicitAppUserModelID;

    if aumid.is_empty() || display_name.is_empty() {
        return false;
    }

    fn to_wide(s: &str) -> Vec<u16> {
        s.encode_utf16().chain(std::iter::once(0)).collect()
    }

    let subkey = to_wide(&format!("Software\\Classes\\AppUserModelId\\{aumid}"));
    let mut hkey: HKEY = std::ptr::null_mut();
    // SAFETY: `subkey` is NUL-terminated UTF-16 and `hkey` receives the opened/created key handle.
    let reg_ok = unsafe { RegCreateKeyW(HKEY_CURRENT_USER, subkey.as_ptr(), &mut hkey) == ERROR_SUCCESS };
    if reg_ok && !hkey.is_null() {
        let set_sz = |name: &str, value: &str| {
            let name_w = to_wide(name);
            let value_w = to_wide(value);
            let bytes = (value_w.len() * std::mem::size_of::<u16>()) as u32;
            // SAFETY: `hkey` is an open registry key and both UTF-16 buffers are NUL-terminated.
            unsafe {
                RegSetValueExW(
                    hkey,
                    name_w.as_ptr(),
                    0,
                    REG_SZ,
                    value_w.as_ptr() as *const u8,
                    bytes,
                );
            }
        };
        set_sz("DisplayName", display_name);
        set_sz("IconBackgroundColor", "FF121212");
        if let Some(icon) = icon_path.filter(|p| !p.is_empty()) {
            set_sz("IconUri", icon);
        }
        // SAFETY: `hkey` was opened by `RegCreateKeyExW` above.
        unsafe {
            RegCloseKey(hkey);
        }
    }

    let aumid_w = to_wide(aumid);
    // SAFETY: `aumid_w` is a valid NUL-terminated UTF-16 string.
    let aumid_ok = unsafe { SetCurrentProcessExplicitAppUserModelID(aumid_w.as_ptr()) >= 0 };
    reg_ok && aumid_ok
}

#[cfg(not(windows))]
pub fn register_app_identity(_aumid: &str, _display_name: &str, _icon_path: Option<&str>) -> bool {
    false
}
