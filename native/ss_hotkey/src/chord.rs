//! Pure chord translation: Kotlin's modifier bits and key names to `global-hotkey` types. No OS calls, so the
//! mapping is unit-tested on any machine.

use global_hotkey::hotkey::{Code, Modifiers};

pub const MOD_CONTROL: u32 = 1 << 0;
pub const MOD_ALT: u32 = 1 << 1;
pub const MOD_SHIFT: u32 = 1 << 2;
pub const MOD_META: u32 = 1 << 3;

pub fn modifiers_from_bits(bits: u32) -> Modifiers {
    let mut modifiers = Modifiers::empty();
    if bits & MOD_CONTROL != 0 {
        modifiers |= Modifiers::CONTROL;
    }
    if bits & MOD_ALT != 0 {
        modifiers |= Modifiers::ALT;
    }
    if bits & MOD_SHIFT != 0 {
        modifiers |= Modifiers::SHIFT;
    }
    if bits & MOD_META != 0 {
        modifiers |= Modifiers::META;
    }
    modifiers
}

/// Maps our platform-independent key names ("N", "F5", "Space", "ArrowUp") to a physical key code.
pub fn code_for_key(key: &str) -> Option<Code> {
    let trimmed = key.trim();
    if trimmed.is_empty() {
        return None;
    }
    let upper = trimmed.to_ascii_uppercase();
    if let Some(code) = named_key(&upper) {
        return Some(code);
    }
    if upper.len() == 1 {
        let c = upper.chars().next()?;
        if let Some(code) = letter_key(c) {
            return Some(code);
        }
        if let Some(code) = digit_key(c) {
            return Some(code);
        }
        return None;
    }
    if let Some(stripped) = upper.strip_prefix('F') {
        let number = stripped.parse::<u8>().ok()?;
        return f_key(number);
    }
    None
}

fn named_key(upper: &str) -> Option<Code> {
    match upper {
        "SPACE" => Some(Code::Space),
        "ENTER" | "RETURN" => Some(Code::Enter),
        "ESC" | "ESCAPE" => Some(Code::Escape),
        "TAB" => Some(Code::Tab),
        "BACKSPACE" => Some(Code::Backspace),
        "DELETE" | "DEL" => Some(Code::Delete),
        "INSERT" | "INS" => Some(Code::Insert),
        "HOME" => Some(Code::Home),
        "END" => Some(Code::End),
        "PAGEUP" | "PGUP" => Some(Code::PageUp),
        "PAGEDOWN" | "PGDN" => Some(Code::PageDown),
        "UP" | "ARROWUP" => Some(Code::ArrowUp),
        "DOWN" | "ARROWDOWN" => Some(Code::ArrowDown),
        "LEFT" | "ARROWLEFT" => Some(Code::ArrowLeft),
        "RIGHT" | "ARROWRIGHT" => Some(Code::ArrowRight),
        "MINUS" | "-" => Some(Code::Minus),
        "EQUAL" | "=" => Some(Code::Equal),
        "BRACKETLEFT" | "[" => Some(Code::BracketLeft),
        "BRACKETRIGHT" | "]" => Some(Code::BracketRight),
        "BACKSLASH" | "\\" => Some(Code::Backslash),
        "SEMICOLON" | ";" => Some(Code::Semicolon),
        "QUOTE" | "'" => Some(Code::Quote),
        "BACKQUOTE" | "`" => Some(Code::Backquote),
        "COMMA" | "," => Some(Code::Comma),
        "PERIOD" | "." => Some(Code::Period),
        "SLASH" | "/" => Some(Code::Slash),
        _ => None,
    }
}

fn letter_key(c: char) -> Option<Code> {
    Some(match c {
        'A' => Code::KeyA,
        'B' => Code::KeyB,
        'C' => Code::KeyC,
        'D' => Code::KeyD,
        'E' => Code::KeyE,
        'F' => Code::KeyF,
        'G' => Code::KeyG,
        'H' => Code::KeyH,
        'I' => Code::KeyI,
        'J' => Code::KeyJ,
        'K' => Code::KeyK,
        'L' => Code::KeyL,
        'M' => Code::KeyM,
        'N' => Code::KeyN,
        'O' => Code::KeyO,
        'P' => Code::KeyP,
        'Q' => Code::KeyQ,
        'R' => Code::KeyR,
        'S' => Code::KeyS,
        'T' => Code::KeyT,
        'U' => Code::KeyU,
        'V' => Code::KeyV,
        'W' => Code::KeyW,
        'X' => Code::KeyX,
        'Y' => Code::KeyY,
        'Z' => Code::KeyZ,
        _ => return None,
    })
}

fn digit_key(c: char) -> Option<Code> {
    Some(match c {
        '0' => Code::Digit0,
        '1' => Code::Digit1,
        '2' => Code::Digit2,
        '3' => Code::Digit3,
        '4' => Code::Digit4,
        '5' => Code::Digit5,
        '6' => Code::Digit6,
        '7' => Code::Digit7,
        '8' => Code::Digit8,
        '9' => Code::Digit9,
        _ => return None,
    })
}

fn f_key(number: u8) -> Option<Code> {
    Some(match number {
        1 => Code::F1,
        2 => Code::F2,
        3 => Code::F3,
        4 => Code::F4,
        5 => Code::F5,
        6 => Code::F6,
        7 => Code::F7,
        8 => Code::F8,
        9 => Code::F9,
        10 => Code::F10,
        11 => Code::F11,
        12 => Code::F12,
        13 => Code::F13,
        14 => Code::F14,
        15 => Code::F15,
        16 => Code::F16,
        17 => Code::F17,
        18 => Code::F18,
        19 => Code::F19,
        20 => Code::F20,
        21 => Code::F21,
        22 => Code::F22,
        23 => Code::F23,
        24 => Code::F24,
        _ => return None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn modifier_bits_match_the_kotlin_contract() {
        assert_eq!(modifiers_from_bits(0), Modifiers::empty());
        assert_eq!(modifiers_from_bits(MOD_CONTROL), Modifiers::CONTROL);
        assert_eq!(modifiers_from_bits(MOD_ALT), Modifiers::ALT);
        assert_eq!(modifiers_from_bits(MOD_SHIFT), Modifiers::SHIFT);
        assert_eq!(modifiers_from_bits(MOD_META), Modifiers::META);
        assert_eq!(
            modifiers_from_bits(MOD_CONTROL | MOD_ALT),
            Modifiers::CONTROL | Modifiers::ALT
        );
        assert_eq!(
            modifiers_from_bits(MOD_CONTROL | MOD_ALT | MOD_SHIFT | MOD_META),
            Modifiers::CONTROL | Modifiers::ALT | Modifiers::SHIFT | Modifiers::META
        );
    }

    #[test]
    fn quick_note_default_chord_is_ctrl_alt_n() {
        let code = code_for_key("N").expect("N maps");
        let mods = modifiers_from_bits(MOD_CONTROL | MOD_ALT);
        assert_eq!(code, Code::KeyN);
        assert!(mods.contains(Modifiers::CONTROL));
        assert!(mods.contains(Modifiers::ALT));
        assert!(!mods.contains(Modifiers::SHIFT));
    }

    #[test]
    fn letters_and_digits_are_case_insensitive() {
        assert_eq!(code_for_key("n"), Some(Code::KeyN));
        assert_eq!(code_for_key(" N "), Some(Code::KeyN));
        assert_eq!(code_for_key("5"), Some(Code::Digit5));
    }

    #[test]
    fn function_keys_and_named_keys_parse() {
        assert_eq!(code_for_key("F1"), Some(Code::F1));
        assert_eq!(code_for_key("f24"), Some(Code::F24));
        assert_eq!(code_for_key("F25"), None);
        assert_eq!(code_for_key("Space"), Some(Code::Space));
        assert_eq!(code_for_key("escape"), Some(Code::Escape));
        assert_eq!(code_for_key("ArrowUp"), Some(Code::ArrowUp));
        assert_eq!(code_for_key("pgdn"), Some(Code::PageDown));
    }

    #[test]
    fn unknown_keys_are_rejected() {
        assert_eq!(code_for_key(""), None);
        assert_eq!(code_for_key("   "), None);
        assert_eq!(code_for_key("Hyper"), None);
        assert_eq!(code_for_key("F0"), None);
        assert_eq!(code_for_key("F100"), None);
    }
}
