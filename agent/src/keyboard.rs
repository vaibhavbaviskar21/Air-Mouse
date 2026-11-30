use std::io;

use windows_sys::Win32::{
    System::Shutdown::LockWorkStation,
    UI::Input::KeyboardAndMouse::{
        INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP,
        KEYEVENTF_UNICODE,
    },
};

use crate::input;

pub const RELEASE: u8 = 3;

pub struct Command<'a> {
    pub number: u32,
    pub operation: u8,
    data: &'a [u8],
}

impl<'a> Command<'a> {
    pub fn decode(body: &'a [u8; 18]) -> Option<Self> {
        let number = u32::from_le_bytes(body[..4].try_into().ok()?);
        let operation = body[4];
        let size = usize::from(body[5]);
        let data = body.get(6..6 + size)?;
        let valid = match operation {
            1 | 2 => size == 2 && valid_key(u16_at(data)),
            3 | 6 => size == 0,
            4 => (2..=12).contains(&size) && size % 2 == 0,
            5 => size == 3 && data[0] < 16 && valid_key(u16_at(&data[1..])),
            7 => size == 2 && matches!(u16_at(data) as i16, -120 | 120),
            _ => false,
        };
        (valid && number > 0).then_some(Self {
            number,
            operation,
            data,
        })
    }
}

pub struct Keyboard {
    held: [bool; 256],
}

impl Default for Keyboard {
    fn default() -> Self {
        Self { held: [false; 256] }
    }
}

impl Keyboard {
    pub fn apply(&mut self, command: &Command<'_>) -> io::Result<()> {
        match command.operation {
            1 | 2 => self.set(u16_at(command.data), command.operation == 1),
            RELEASE => self.release(),
            4 => {
                let mut events = Vec::with_capacity(command.data.len());
                for item in command.data.chunks_exact(2).map(u16_at) {
                    match item {
                        10 => events.extend([key(13, true), key(13, false)]),
                        13 => {}
                        _ => events.extend([unicode(item, true), unicode(item, false)]),
                    }
                }
                if events.is_empty() {
                    Ok(())
                } else {
                    input::inject(&events)
                }
            }
            5 => {
                let code = u16_at(&command.data[1..]);
                self.with_modifiers(command.data[0], &[key(code, true), key(code, false)])
            }
            6 => {
                self.release()?;
                if unsafe { LockWorkStation() } != 0 {
                    Ok(())
                } else {
                    Err(io::Error::last_os_error())
                }
            }
            7 => self.with_modifiers(1, &[input::wheel(u16_at(command.data) as i16)]),
            _ => unreachable!("validated keyboard command"),
        }
    }

    fn set(&mut self, code: u16, down: bool) -> io::Result<()> {
        let held = &mut self.held[usize::from(code)];
        if *held != down {
            input::inject(&[key(code, down)])?;
            *held = down;
        }
        Ok(())
    }

    fn with_modifiers(&mut self, mask: u8, events: &[INPUT]) -> io::Result<()> {
        let modifiers = [0x11, 0x12, 0x10, 0x5b];
        let active: Vec<_> = modifiers
            .into_iter()
            .enumerate()
            .filter_map(|(index, code)| {
                (mask & (1 << index) != 0 && !self.held[usize::from(code)]).then_some(code)
            })
            .collect();
        let mut inputs = Vec::with_capacity(events.len() + 8);
        inputs.extend(active.iter().copied().map(|code| key(code, true)));
        inputs.extend_from_slice(events);
        inputs.extend(active.iter().rev().copied().map(|code| key(code, false)));
        let result = input::inject(&inputs);
        if result.is_err() {
            for code in active {
                self.held[usize::from(code)] = true;
            }
            let _ = self.release();
        }
        result
    }

    pub fn release(&mut self) -> io::Result<()> {
        if !self.held.iter().any(|held| *held) {
            return Ok(());
        }
        let releases: Vec<_> = self
            .held
            .iter()
            .enumerate()
            .filter_map(|(code, held)| held.then(|| key(code as u16, false)))
            .collect();
        input::inject(&releases)?;
        self.held.fill(false);
        Ok(())
    }
}

impl Drop for Keyboard {
    fn drop(&mut self) {
        let _ = self.release();
    }
}

fn u16_at(bytes: &[u8]) -> u16 {
    u16::from_le_bytes([bytes[0], bytes[1]])
}
fn valid_key(code: u16) -> bool {
    (1..=0xfe).contains(&code)
}

fn key(code: u16, down: bool) -> INPUT {
    let flags = if matches!(code, 0x21..=0x2e | 0x5b..=0x5d | 0xa3 | 0xa5) {
        KEYEVENTF_EXTENDEDKEY
    } else {
        0
    };
    keyboard_input(code, 0, flags, down)
}

fn unicode(unit: u16, down: bool) -> INPUT {
    keyboard_input(0, unit, KEYEVENTF_UNICODE, down)
}

fn keyboard_input(code: u16, scan: u16, flags: u32, down: bool) -> INPUT {
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: code,
                wScan: scan,
                dwFlags: flags | if down { 0 } else { KEYEVENTF_KEYUP },
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}
