use std::io;

use windows_sys::Win32::UI::Input::KeyboardAndMouse::{
    SendInput, INPUT, INPUT_0, INPUT_MOUSE, MOUSEEVENTF_HWHEEL, MOUSEEVENTF_LEFTDOWN,
    MOUSEEVENTF_LEFTUP, MOUSEEVENTF_MOVE, MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP,
    MOUSEEVENTF_WHEEL, MOUSEINPUT,
};

use crate::wire::State;

const WHEEL_DELTA: i32 = 120;
const SCROLL_UNITS_PER_NOTCH: i64 = 18 * 256;

#[derive(Default)]
pub struct Mouse {
    previous: State,
    remainder: [i32; 4],
}

impl Mouse {
    pub fn held_buttons(&self) -> u8 {
        self.previous.buttons
    }

    pub fn apply(&mut self, state: State) -> io::Result<()> {
        let mut steps = [0; 4];
        let mut remainder = self.remainder;
        for axis in 0..4 {
            let delta = state.totals[axis].wrapping_sub(self.previous.totals[axis]);
            let units = i64::from(delta) + i64::from(remainder[axis]);
            if axis < 2 {
                steps[axis] = (units / 256) as i32;
                remainder[axis] = (units % 256) as i32;
            } else {
                (steps[axis], remainder[axis]) = scroll_step(units);
            }
        }
        let mut inputs = [event(0, 0, 0, 0); 4];
        let mut count = 0;
        if steps[0] != 0 || steps[1] != 0 {
            inputs[count] = event(MOUSEEVENTF_MOVE, steps[0], steps[1], 0);
            count += 1;
        }
        for (steps, flag) in [
            (steps[2], MOUSEEVENTF_HWHEEL),
            (steps[3], MOUSEEVENTF_WHEEL),
        ] {
            if steps != 0 {
                inputs[count] = event(flag, 0, 0, steps as u32);
                count += 1;
            }
        }
        let mut flags = 0;
        let changed = self.previous.buttons ^ state.buttons;
        for (mask, down, up) in [
            (1, MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
            (2, MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
        ] {
            if changed & mask != 0 {
                flags |= if state.buttons & mask != 0 { down } else { up };
            }
        }
        if flags != 0 {
            inputs[count] = event(flags, 0, 0, 0);
            count += 1;
        }
        if count > 0 {
            inject(&inputs[..count])?;
        }
        self.previous = state;
        self.remainder = remainder;
        Ok(())
    }

    pub fn release(&mut self) -> io::Result<()> {
        self.apply(State {
            buttons: 0,
            ..self.previous
        })
    }

    pub fn rebase(&mut self, state: State) {
        self.previous.totals = state.totals;
        self.remainder = [0; 4];
    }
}

fn scroll_step(units: i64) -> (i32, i32) {
    // Some Windows targets only respond to full wheel detents. Carry fractional
    // motion across snapshots, and keep each delta within a signed wheel message.
    let limit = i64::from(i16::MAX) / i64::from(WHEEL_DELTA);
    let notches = (units / SCROLL_UNITS_PER_NOTCH).clamp(-limit, limit);
    (
        (notches as i32) * WHEEL_DELTA,
        (units % SCROLL_UNITS_PER_NOTCH) as i32,
    )
}

#[cfg(test)]
mod tests {
    use super::{scroll_step, SCROLL_UNITS_PER_NOTCH, WHEEL_DELTA};

    #[test]
    fn scroll_accumulates_and_emits_full_windows_detents() {
        let (delta, rest) = scroll_step(11 * 256);
        assert_eq!(delta, 0);
        assert_eq!(
            scroll_step(i64::from(rest) + 9 * 256),
            (WHEEL_DELTA, 2 * 256)
        );
        assert_eq!(
            scroll_step(-2 * SCROLL_UNITS_PER_NOTCH - 20),
            (-2 * WHEEL_DELTA, -20)
        );
    }
}

impl Drop for Mouse {
    fn drop(&mut self) {
        let _ = self.release();
    }
}

fn event(flags: u32, x: i32, y: i32, data: u32) -> INPUT {
    INPUT {
        r#type: INPUT_MOUSE,
        Anonymous: INPUT_0 {
            mi: MOUSEINPUT {
                dx: x,
                dy: y,
                mouseData: data,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

pub fn wheel(delta: i16) -> INPUT {
    event(MOUSEEVENTF_WHEEL, 0, 0, i32::from(delta) as u32)
}

pub fn inject(events: &[INPUT]) -> io::Result<()> {
    let sent = unsafe {
        SendInput(
            events.len() as u32,
            events.as_ptr(),
            size_of::<INPUT>() as i32,
        )
    };
    if sent as usize == events.len() {
        Ok(())
    } else {
        Err(io::Error::other(format!(
            "SendInput applied {sent}/{} events",
            events.len()
        )))
    }
}
