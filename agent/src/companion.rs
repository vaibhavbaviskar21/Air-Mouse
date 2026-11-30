use std::{
    cell::RefCell,
    env, fs, io,
    mem::{size_of, zeroed},
    net::SocketAddrV4,
    path::PathBuf,
    ptr::{null, null_mut},
    sync::{atomic::Ordering, Arc},
};

use qrcode::{types::Color, QrCode};
use windows_sys::Win32::{
    Foundation::*,
    Graphics::Gdi::*,
    System::{DataExchange::*, LibraryLoader::GetModuleHandleW, Memory::*, Registry::*},
    UI::{
        Controls::{DRAWITEMSTRUCT, ODS_FOCUS, ODS_SELECTED},
        HiDpi::*,
        Shell::*,
        WindowsAndMessaging::*,
    },
};

use crate::{Agent, Status};

const TRAY_EVENT: u32 = WM_APP + 1;
const TICK: usize = 1;
const OVERVIEW: u16 = 10;
const PAIR: u16 = 11;
const DEVICES: u16 = 12;
const DIAGNOSTICS: u16 = 13;
const PREFERENCES: u16 = 14;
const PAUSE: u16 = 20;
const COPY: u16 = 21;
const FRESH: u16 = 22;
const REVOKE: u16 = 23;
const APPEARANCE: u16 = 24;
const CLOSE_PREF: u16 = 25;
const STARTUP: u16 = 26;
const EXIT: u16 = 27;
const BUTTONS: &[(u16, &str)] = &[
    (OVERVIEW, "Overview"),
    (PAIR, "Pair a phone"),
    (DEVICES, "Devices"),
    (DIAGNOSTICS, "Diagnostics"),
    (PREFERENCES, "Preferences"),
    (PAUSE, "Pause input"),
    (COPY, "Copy pairing code"),
    (FRESH, "Generate fresh code"),
    (REVOKE, "Revoke phone access"),
    (APPEARANCE, "Appearance"),
    (CLOSE_PREF, "Keep running in tray"),
    (STARTUP, "Start with Windows"),
];

#[derive(Clone, Copy, Default)]
enum Appearance {
    #[default]
    System,
    Dark,
    Light,
}

impl Appearance {
    fn name(self) -> &'static str {
        match self {
            Self::System => "System",
            Self::Dark => "Dark",
            Self::Light => "Light",
        }
    }

    fn next(self) -> Self {
        match self {
            Self::System => Self::Dark,
            Self::Dark => Self::Light,
            Self::Light => Self::System,
        }
    }
}

struct Preferences {
    appearance: Appearance,
    minimize: bool,
}

impl Preferences {
    fn path() -> Option<PathBuf> {
        Some(
            PathBuf::from(env::var_os("LOCALAPPDATA")?)
                .join("air.")
                .join("preferences.ini"),
        )
    }

    fn load() -> Self {
        let contents = Self::path()
            .and_then(|path| fs::read_to_string(path).ok())
            .unwrap_or_default();
        Self {
            appearance: if contents.lines().any(|line| line == "appearance=Dark") {
                Appearance::Dark
            } else if contents.lines().any(|line| line == "appearance=Light") {
                Appearance::Light
            } else {
                Appearance::System
            },
            minimize: !contents.lines().any(|line| line == "minimize=false"),
        }
    }

    fn save(&self) -> io::Result<()> {
        let path = Self::path().ok_or_else(|| io::Error::other("Local AppData is unavailable"))?;
        fs::create_dir_all(path.parent().unwrap())?;
        fs::write(
            path,
            format!(
                "appearance={}\nminimize={}\n",
                self.appearance.name(),
                self.minimize
            ),
        )
    }
}

struct Palette {
    background: u32,
    surface: u32,
    raised: u32,
    foreground: u32,
    muted: u32,
    line: u32,
}

impl Palette {
    fn new(appearance: Appearance) -> Self {
        let dark = match appearance {
            Appearance::Dark => true,
            Appearance::Light => false,
            Appearance::System => system_dark(),
        };
        if dark {
            Self {
                background: rgb(0x121212),
                surface: rgb(0x1a1a1a),
                raised: rgb(0x252525),
                foreground: rgb(0xffffff),
                muted: rgb(0x9b9b9b),
                line: rgb(0x373737),
            }
        } else {
            Self {
                background: rgb(0xf7f7f5),
                surface: rgb(0xefefec),
                raised: rgb(0xe8e8e4),
                foreground: rgb(0x181818),
                muted: rgb(0x595956),
                line: rgb(0xdededa),
            }
        }
    }
}

struct Companion {
    agent: Arc<Agent>,
    live: Status,
    address: SocketAddrV4,
    page: u16,
    prefs: Preferences,
    startup: bool,
    paused: bool,
    dpi: i32,
    note: String,
    qr: Option<QrCode>,
    icon: HICON,
    tray_added: bool,
    taskbar_created: u32,
}

#[cfg(feature = "windows-gui")]
const WINDOW_CLASS: &str = "AirMouseInstalledCompanion";
#[cfg(not(feature = "windows-gui"))]
const WINDOW_CLASS: &str = "AirMouseCompanion";

pub fn reuse_window(minimized: bool) -> bool {
    unsafe {
        let wnd = FindWindowW(wide(WINDOW_CLASS).as_ptr(), null());
        if wnd.is_null() {
            return false;
        }
        if !minimized {
            show_window(wnd);
        }
        true
    }
}

pub fn show_start_error(message: &str) {
    unsafe {
        MessageBoxW(
            null_mut(),
            wide(message).as_ptr(),
            wide("Could not start air.").as_ptr(),
            MB_OK | MB_ICONERROR,
        );
    }
}

pub fn run(agent: Arc<Agent>, address: SocketAddrV4, minimized: bool) -> io::Result<()> {
    unsafe {
        SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
        let instance = GetModuleHandleW(null());
        let class = wide(WINDOW_CLASS);
        let icon = LoadIconW(null_mut(), IDI_APPLICATION);
        let descriptor = WNDCLASSW {
            lpfnWndProc: Some(window_proc),
            hInstance: instance,
            hIcon: icon,
            hCursor: LoadCursorW(null_mut(), IDC_ARROW),
            lpszClassName: class.as_ptr(),
            ..zeroed()
        };
        if RegisterClassW(&descriptor) == 0 {
            return Err(io::Error::last_os_error());
        }
        let live = agent.status.lock().unwrap().clone();
        let mut state = Box::new(RefCell::new(Companion {
            qr: pairing_qr(&live),
            agent,
            live,
            address,
            page: OVERVIEW,
            prefs: Preferences::load(),
            startup: startup_enabled(),
            paused: false,
            dpi: 96,
            note: String::new(),
            icon,
            tray_added: false,
            taskbar_created: RegisterWindowMessageW(wide("TaskbarCreated").as_ptr()),
        }));
        let dpi = GetDpiForSystem().max(96) as i32;
        let wnd = CreateWindowExW(
            0,
            class.as_ptr(),
            wide("air. | Windows companion").as_ptr(),
            WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN,
            CW_USEDEFAULT,
            CW_USEDEFAULT,
            760 * dpi / 96,
            560 * dpi / 96,
            null_mut(),
            null_mut(),
            instance,
            (&mut *state as *mut RefCell<Companion>).cast(),
        );
        if wnd.is_null() {
            return Err(io::Error::last_os_error());
        }
        let tray_added = state.borrow().tray_added;
        if !minimized || !tray_added {
            ShowWindow(wnd, SW_SHOW);
            ShowWindow(wnd, SW_RESTORE);
        }
        let mut message: MSG = zeroed();
        loop {
            match GetMessageW(&mut message, null_mut(), 0, 0) {
                -1 => return Err(io::Error::last_os_error()),
                0 => break,
                _ => {
                    if IsDialogMessageW(wnd, &message) == 0 {
                        TranslateMessage(&message);
                        DispatchMessageW(&message);
                    }
                }
            }
        }
    }
    Ok(())
}

unsafe extern "system" fn window_proc(wnd: HWND, event: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    if event == WM_NCCREATE {
        let create = &*(l as *const CREATESTRUCTW);
        SetWindowLongPtrW(wnd, GWLP_USERDATA, create.lpCreateParams as isize);
        return DefWindowProcW(wnd, event, w, l);
    }
    if event == WM_DESTROY {
        KillTimer(wnd, TICK);
        Shell_NotifyIconW(NIM_DELETE, &tray_data(wnd));
        SetWindowLongPtrW(wnd, GWLP_USERDATA, 0);
        PostQuitMessage(0);
        return 0;
    }
    let state = GetWindowLongPtrW(wnd, GWLP_USERDATA) as *const RefCell<Companion>;
    if state.is_null() {
        return DefWindowProcW(wnd, event, w, l);
    }
    // Win32 can synchronously re-enter this procedure while arranging child controls.
    let Ok(mut state) = (*state).try_borrow_mut() else {
        return DefWindowProcW(wnd, event, w, l);
    };
    if event == state.taskbar_created && event != 0 {
        state.tray_added = tray_add(wnd, state.icon);
        return 0;
    }
    match event {
        WM_CREATE => {
            state.dpi = GetDpiForWindow(wnd).max(96) as i32;
            let kind = wide("BUTTON");
            for (id, label) in BUTTONS {
                CreateWindowExW(
                    0,
                    kind.as_ptr(),
                    wide(label).as_ptr(),
                    WS_CHILD | WS_TABSTOP | BS_OWNERDRAW as u32,
                    0,
                    0,
                    0,
                    0,
                    wnd,
                    usize::from(*id) as HMENU,
                    null_mut(),
                    null(),
                );
            }
            state.tray_added = tray_add(wnd, state.icon);
            SetTimer(wnd, TICK, 1000, None);
            state.layout(wnd);
        }
        WM_SIZE => state.layout(wnd),
        WM_DPICHANGED => {
            state.dpi = (w & 0xffff) as i32;
            let bounds = &*(l as *const RECT);
            SetWindowPos(
                wnd,
                null_mut(),
                bounds.left,
                bounds.top,
                bounds.right - bounds.left,
                bounds.bottom - bounds.top,
                SWP_NOACTIVATE | SWP_NOZORDER,
            );
            state.layout(wnd);
        }
        WM_GETMINMAXINFO => {
            let bounds = &mut *(l as *mut MINMAXINFO);
            bounds.ptMinTrackSize.x = state.dp(580);
            bounds.ptMinTrackSize.y = state.dp(520);
        }
        WM_PAINT => state.paint(wnd),
        WM_ERASEBKGND => return 1,
        WM_DRAWITEM => {
            let item = &*(l as *const DRAWITEMSTRUCT);
            state.paint_button(item);
            return 1;
        }
        WM_COMMAND if (w >> 16) == 0 => {
            let id = w as u16;
            if id == EXIT {
                DestroyWindow(wnd);
                return 0;
            }
            state.command(wnd, id);
        }
        WM_TIMER if w == TICK => state.tick(wnd),
        WM_SETTINGCHANGE => {
            InvalidateRect(wnd, null(), 0);
            for (id, _) in BUTTONS {
                InvalidateRect(GetDlgItem(wnd, i32::from(*id)), null(), 0);
            }
        }
        WM_CLOSE => {
            if state.prefs.minimize && state.tray_added {
                ShowWindow(wnd, SW_HIDE);
            } else {
                DestroyWindow(wnd);
            }
        }
        TRAY_EVENT => match l as u32 {
            WM_LBUTTONDBLCLK => show_window(wnd),
            WM_RBUTTONUP | WM_CONTEXTMENU => state.tray_menu(wnd),
            _ => {}
        },
        _ => return DefWindowProcW(wnd, event, w, l),
    }
    0
}

impl Companion {
    fn dp(&self, value: i32) -> i32 {
        (value * self.dpi + 48) / 96
    }

    unsafe fn layout(&self, wnd: HWND) {
        let mut bounds: RECT = zeroed();
        GetClientRect(wnd, &mut bounds);
        let x = self.dp(188);
        let available = (bounds.right - x - self.dp(26)).max(self.dp(190));
        for (id, _) in BUTTONS {
            let child = GetDlgItem(wnd, i32::from(*id));
            let layout = match *id {
                OVERVIEW..=PREFERENCES => Some((
                    self.dp(16),
                    self.dp(102 + i32::from(*id - OVERVIEW) * 46),
                    self.dp(140),
                )),
                PAUSE if self.page == OVERVIEW => {
                    Some((x, self.dp(332), available.min(self.dp(210))))
                }
                COPY if self.page == PAIR && self.live.phone.is_none() => {
                    Some((x, self.dp(340), available.min(self.dp(210))))
                }
                FRESH if self.page == PAIR => Some((
                    x,
                    self.dp(if self.live.phone.is_none() { 390 } else { 198 }),
                    available.min(self.dp(210)),
                )),
                REVOKE if self.page == DEVICES && self.live.phone.is_some() => {
                    Some((x, self.dp(212), available.min(self.dp(210))))
                }
                APPEARANCE if self.page == PREFERENCES => Some((x, self.dp(124), available)),
                CLOSE_PREF if self.page == PREFERENCES => Some((x, self.dp(178), available)),
                STARTUP if self.page == PREFERENCES => Some((x, self.dp(232), available)),
                _ => None,
            };
            if let Some((left, top, width)) = layout {
                MoveWindow(child, left, top, width, self.dp(40), 1);
                ShowWindow(child, SW_SHOW);
            } else {
                ShowWindow(child, SW_HIDE);
            }
        }
        self.button_text(
            wnd,
            PAUSE,
            if self.paused {
                "Resume input"
            } else {
                "Pause input"
            },
        );
        self.button_text(
            wnd,
            APPEARANCE,
            &format!("Appearance  ·  {}", self.prefs.appearance.name()),
        );
        self.button_text(
            wnd,
            CLOSE_PREF,
            if self.prefs.minimize {
                "Window close  ·  Minimize to tray"
            } else {
                "Window close  ·  Exit"
            },
        );
        self.button_text(
            wnd,
            STARTUP,
            if self.startup {
                "Start with Windows  ·  On"
            } else {
                "Start with Windows  ·  Off"
            },
        );
        InvalidateRect(wnd, null(), 0);
    }

    unsafe fn button_text(&self, wnd: HWND, id: u16, label: &str) {
        SetWindowTextW(GetDlgItem(wnd, i32::from(id)), wide(label).as_ptr());
    }

    unsafe fn command(&mut self, wnd: HWND, id: u16) {
        self.note.clear();
        match id {
            OVERVIEW..=PREFERENCES => {
                self.page = id;
                show_window(wnd);
            }
            PAUSE => {
                self.paused = !self.paused;
                self.agent.paused.store(self.paused, Ordering::Relaxed);
            }
            COPY if self.live.phone.is_none() => {
                self.note = match clipboard(wnd, &self.live.pairing_code) {
                    Ok(()) => "Pairing code copied.".into(),
                    Err(error) => format!("Could not copy the code. {error}"),
                };
            }
            FRESH | REVOKE => {
                self.agent.rotate.store(true, Ordering::Release);
                self.note = "Creating a fresh pairing code…".into();
            }
            APPEARANCE => {
                self.prefs.appearance = self.prefs.appearance.next();
                if self.prefs.save().is_err() {
                    self.note = "The appearance preference could not be saved.".into();
                }
            }
            CLOSE_PREF => {
                self.prefs.minimize = !self.prefs.minimize;
                if self.prefs.save().is_err() {
                    self.note = "The window preference could not be saved.".into();
                }
            }
            STARTUP => match set_startup(!self.startup) {
                Ok(()) => self.startup = !self.startup,
                Err(error) => self.note = format!("Could not change startup. {error}"),
            },
            _ => return,
        }
        self.layout(wnd);
        for (id, _) in BUTTONS {
            InvalidateRect(GetDlgItem(wnd, i32::from(*id)), null(), 0);
        }
    }

    unsafe fn tick(&mut self, wnd: HWND) {
        let status = self.agent.status.lock().unwrap().clone();
        if status == self.live {
            return;
        }
        let reflow = status.phone.is_some() != self.live.phone.is_some()
            || status.pairing_code != self.live.pairing_code;
        if status.error != self.live.error {
            if let Some(error) = &status.error {
                tray_notice(wnd, "Receiver error", error);
            }
        } else if status.online != self.live.online && IsWindowVisible(wnd) == 0 {
            tray_notice(
                wnd,
                if status.online {
                    "Phone connected"
                } else {
                    "Phone disconnected"
                },
                if status.online {
                    "The encrypted Wi-Fi session is active."
                } else {
                    "Held remote input has been released."
                },
            );
        }
        if status.pairing_code != self.live.pairing_code {
            self.qr = pairing_qr(&status);
            self.note = "A fresh pairing code is ready.".into();
        }
        self.live = status;
        if reflow {
            self.layout(wnd);
        } else {
            InvalidateRect(wnd, null(), 0);
        }
    }

    unsafe fn paint(&self, wnd: HWND) {
        let mut paint: PAINTSTRUCT = zeroed();
        let dc = BeginPaint(wnd, &mut paint);
        let mut bounds: RECT = zeroed();
        GetClientRect(wnd, &mut bounds);
        let colors = Palette::new(self.prefs.appearance);
        fill(dc, bounds, colors.background);
        fill(
            dc,
            RECT {
                right: self.dp(168),
                ..bounds
            },
            colors.surface,
        );
        fill(
            dc,
            RECT {
                left: self.dp(168),
                right: self.dp(169),
                ..bounds
            },
            colors.line,
        );
        let canvas = Canvas {
            dc,
            palette: &colors,
            window: self,
            right: bounds.right,
        };
        canvas.text("air.", 24, 28, 36, true, colors.foreground);
        let title = match self.page {
            PAIR => "Pair a phone",
            DEVICES => "Devices",
            DIAGNOSTICS => "Diagnostics",
            PREFERENCES => "Preferences",
            _ => "Overview",
        };
        canvas.text(title, 188, 36, 28, true, colors.foreground);
        match self.page {
            PAIR => self.paint_pair(&canvas),
            DEVICES => {
                canvas.text("Paired phone", 188, 108, 15, true, colors.foreground);
                let phone = self
                    .live
                    .phone
                    .map(|source| source.ip().to_string())
                    .unwrap_or_else(|| "No phone paired".into());
                canvas.text(&phone, 188, 140, 21, true, colors.foreground);
                canvas.text(
                    if self.live.online {
                        "Connected · Wi-Fi"
                    } else if self.live.phone.is_some() {
                        "Offline · Code already used"
                    } else {
                        "Pair with the code on the companion."
                    },
                    188,
                    174,
                    14,
                    false,
                    colors.muted,
                );
            }
            DIAGNOSTICS => {
                canvas.metric(108, "Receiver", &self.address.to_string());
                canvas.metric(151, "Accepted packets", &self.live.accepted.to_string());
                canvas.metric(194, "Missed sequence numbers", &self.live.gaps.to_string());
                canvas.metric(237, "Estimated packet loss", &self.loss());
                canvas.metric(280, "Phone round-trip p50 / p99", &self.latency());
                canvas.text("Sequence gaps can include reordered packets. Cursor latency requires a separate measurement.",
                    188, 334, 14, false, colors.muted);
            }
            PREFERENCES => {
                canvas.text(
                    "Appearance, tray behavior and sign-in.",
                    188,
                    88,
                    14,
                    false,
                    colors.muted,
                );
            }
            _ => {
                let status = if self.live.error.is_some() {
                    "Receiver error"
                } else if self.paused {
                    "Input paused"
                } else if self.live.online {
                    "Phone connected"
                } else {
                    "Ready to pair"
                };
                canvas.metric(108, "Agent status", status);
                let phone = self
                    .live
                    .phone
                    .map(|source| source.ip().to_string())
                    .unwrap_or_else(|| "No phone connected".into());
                canvas.metric(151, "Phone", &phone);
                canvas.metric(194, "Transport", "Wi-Fi · ChaCha20-Poly1305");
                canvas.metric(237, "Phone round trip", &self.latency());
                canvas.metric(280, "Estimated packet loss", &self.loss());
            }
        }
        if let Some(error) = &self.live.error {
            canvas.text(error, 188, 416, 14, true, colors.foreground);
        } else if !self.note.is_empty() {
            canvas.text(&self.note, 188, 436, 14, false, colors.muted);
        }
        EndPaint(wnd, &paint);
    }

    fn latency(&self) -> String {
        match self.live.latency.filter(|_| self.live.online) {
            Some((p50, p99, _)) => {
                format!("{:.1} / {:.1} ms", p50 as f64 / 1000.0, p99 as f64 / 1000.0)
            }
            None => "Waiting for phone samples".into(),
        }
    }

    fn loss(&self) -> String {
        let total = self.live.accepted + self.live.gaps;
        if total < 2 {
            "Waiting for samples".into()
        } else {
            format!("{:.2}%", 100.0 * self.live.gaps as f64 / total as f64)
        }
    }

    unsafe fn paint_pair(&self, canvas: &Canvas) {
        if self.live.phone.is_some() {
            canvas.text(
                "The current code has been used.",
                188,
                112,
                18,
                true,
                canvas.palette.foreground,
            );
            canvas.text(
                "Generate a fresh code to replace the current pairing.",
                188,
                144,
                14,
                false,
                canvas.palette.muted,
            );
        } else {
            canvas.text(
                "In the phone app, choose Scan pairing QR on the same Wi-Fi network.",
                188,
                80,
                14,
                false,
                canvas.palette.muted,
            );
            if let Some(qr) = &self.qr {
                canvas.qr(qr, 188, 122);
            }
            canvas.text(
                &self.live.pairing_code,
                188,
                309,
                12,
                false,
                canvas.palette.foreground,
            );
        }
    }

    unsafe fn paint_button(&self, item: &DRAWITEMSTRUCT) {
        let colors = Palette::new(self.prefs.appearance);
        let selected = item.CtlID as u16 == self.page;
        let pressed = item.itemState & u32::from(ODS_SELECTED) != 0;
        let fill_color = if selected {
            colors.foreground
        } else if pressed {
            colors.raised
        } else {
            colors.surface
        };
        fill(item.hDC, item.rcItem, colors.line);
        let mut interior = item.rcItem;
        InflateRect(&mut interior, -1, -1);
        fill(item.hDC, interior, fill_color);
        let mut caption = [0u16; 128];
        let len = GetWindowTextW(item.hwndItem, caption.as_mut_ptr(), caption.len() as i32);
        interior.left += self.dp(12);
        interior.right -= self.dp(12);
        let font = new_font(self.dp(14), true);
        let old = SelectObject(item.hDC, font);
        SetBkMode(item.hDC, TRANSPARENT as i32);
        SetTextColor(
            item.hDC,
            if selected {
                colors.background
            } else {
                colors.foreground
            },
        );
        DrawTextW(
            item.hDC,
            caption.as_ptr(),
            len,
            &mut interior,
            DT_SINGLELINE | DT_VCENTER | DT_NOPREFIX | DT_END_ELLIPSIS,
        );
        SelectObject(item.hDC, old);
        DeleteObject(font);
        if item.itemState & u32::from(ODS_FOCUS) != 0 {
            let mut focus = item.rcItem;
            InflateRect(&mut focus, -3, -3);
            DrawFocusRect(item.hDC, &focus);
        }
    }

    unsafe fn tray_menu(&mut self, wnd: HWND) {
        let menu = CreatePopupMenu();
        for (id, label) in [
            (OVERVIEW, "Open air."),
            (PAIR, "Pair a phone"),
            (DEVICES, "Connected devices"),
            (
                PAUSE,
                if self.paused {
                    "Resume input"
                } else {
                    "Pause input"
                },
            ),
            (STARTUP, "Start with Windows"),
            (EXIT, "Exit"),
        ] {
            let check = if id == STARTUP && self.startup {
                MF_CHECKED
            } else {
                0
            };
            AppendMenuW(
                menu,
                MF_STRING | check,
                usize::from(id),
                wide(label).as_ptr(),
            );
        }
        let mut point: POINT = zeroed();
        GetCursorPos(&mut point);
        SetForegroundWindow(wnd);
        let command = TrackPopupMenu(
            menu,
            TPM_RETURNCMD | TPM_RIGHTBUTTON,
            point.x,
            point.y,
            0,
            wnd,
            null(),
        );
        DestroyMenu(menu);
        // Queue command after the tray window callback releases its state borrow.
        if command != 0 {
            PostMessageW(wnd, WM_COMMAND, command as usize, 0);
        }
        PostMessageW(wnd, WM_NULL, 0, 0);
    }
}

struct Canvas<'a> {
    dc: HDC,
    palette: &'a Palette,
    window: &'a Companion,
    right: i32,
}

impl Canvas<'_> {
    unsafe fn text(&self, value: &str, x: i32, y: i32, size: i32, emphasis: bool, color: u32) {
        let dp = |n| self.window.dp(n);
        let mut bounds = RECT {
            left: dp(x),
            top: dp(y),
            right: self.right - dp(20),
            bottom: dp(y + 52),
        };
        let font = new_font(dp(size), emphasis);
        let old = SelectObject(self.dc, font);
        SetBkMode(self.dc, TRANSPARENT as i32);
        SetTextColor(self.dc, color);
        DrawTextW(
            self.dc,
            wide(value).as_ptr(),
            -1,
            &mut bounds,
            DT_NOPREFIX | DT_WORDBREAK | DT_END_ELLIPSIS,
        );
        SelectObject(self.dc, old);
        DeleteObject(font);
    }

    unsafe fn metric(&self, y: i32, name: &str, value: &str) {
        self.text(name, 188, y, 13, false, self.palette.muted);
        self.text(value, 188, y + 16, 16, true, self.palette.foreground);
        fill(
            self.dc,
            RECT {
                left: self.window.dp(188),
                top: self.window.dp(y + 37),
                right: self.right - self.window.dp(24),
                bottom: self.window.dp(y + 38),
            },
            self.palette.line,
        );
    }

    unsafe fn qr(&self, qr: &QrCode, x: i32, y: i32) {
        let side = qr.width() as i32;
        let cell = (self.window.dp(176) / (side + 8)).max(1);
        let x = self.window.dp(x);
        let y = self.window.dp(y);
        let length = (side + 8) * cell;
        fill(
            self.dc,
            RECT {
                left: x,
                top: y,
                right: x + length,
                bottom: y + length,
            },
            rgb(0xffffff),
        );
        let ink = GetStockObject(BLACK_BRUSH) as HBRUSH;
        for row in 0..side {
            for column in 0..side {
                if qr[(column as usize, row as usize)] == Color::Dark {
                    let left = x + (column + 4) * cell;
                    let top = y + (row + 4) * cell;
                    FillRect(
                        self.dc,
                        &RECT {
                            left,
                            top,
                            right: left + cell,
                            bottom: top + cell,
                        },
                        ink,
                    );
                }
            }
        }
    }
}

fn pairing_qr(status: &Status) -> Option<QrCode> {
    QrCode::new(format!("air:{}", status.pairing_code).as_bytes()).ok()
}

unsafe fn fill(dc: HDC, rect: RECT, color: u32) {
    let brush = CreateSolidBrush(color);
    FillRect(dc, &rect, brush);
    DeleteObject(brush);
}

unsafe fn new_font(height: i32, emphasis: bool) -> HFONT {
    CreateFontW(
        -height,
        0,
        0,
        0,
        if emphasis { 600 } else { 400 },
        0,
        0,
        0,
        DEFAULT_CHARSET as u32,
        OUT_DEFAULT_PRECIS as u32,
        CLIP_DEFAULT_PRECIS as u32,
        CLEARTYPE_QUALITY as u32,
        0,
        wide("Segoe UI").as_ptr(),
    )
}

fn rgb(hex: u32) -> u32 {
    (hex & 0x00ff00) | (hex >> 16) | ((hex & 255) << 16)
}

fn wide(value: &str) -> Vec<u16> {
    value.encode_utf16().chain(Some(0)).collect()
}

fn put_wide(target: &mut [u16], value: &str) {
    for (slot, unit) in target
        .iter_mut()
        .take(value.len().saturating_add(1))
        .zip(value.encode_utf16())
    {
        *slot = unit;
    }
    if let Some(last) = target.last_mut() {
        *last = 0;
    }
}

unsafe fn show_window(wnd: HWND) {
    ShowWindow(wnd, SW_RESTORE);
    SetForegroundWindow(wnd);
}

unsafe fn tray_data(wnd: HWND) -> NOTIFYICONDATAW {
    NOTIFYICONDATAW {
        cbSize: size_of::<NOTIFYICONDATAW>() as u32,
        hWnd: wnd,
        uID: 1,
        ..zeroed()
    }
}

unsafe fn tray_add(wnd: HWND, icon: HICON) -> bool {
    let mut data = tray_data(wnd);
    data.uFlags = NIF_ICON | NIF_MESSAGE | NIF_TIP;
    data.uCallbackMessage = TRAY_EVENT;
    data.hIcon = icon;
    put_wide(&mut data.szTip, "air. | Windows companion");
    Shell_NotifyIconW(NIM_ADD, &data) != 0
}

unsafe fn tray_notice(wnd: HWND, title: &str, message: &str) {
    let mut data = tray_data(wnd);
    data.uFlags = NIF_INFO;
    data.dwInfoFlags = NIIF_INFO;
    put_wide(&mut data.szInfoTitle, title);
    put_wide(&mut data.szInfo, message);
    Shell_NotifyIconW(NIM_MODIFY, &data);
}

unsafe fn clipboard(wnd: HWND, value: &str) -> io::Result<()> {
    let text = wide(value);
    let size = text.len() * size_of::<u16>();
    let buffer = GlobalAlloc(GMEM_MOVEABLE, size);
    if buffer.is_null() {
        return Err(io::Error::last_os_error());
    }
    let data = GlobalLock(buffer) as *mut u16;
    if data.is_null() {
        GlobalFree(buffer);
        return Err(io::Error::last_os_error());
    }
    data.copy_from_nonoverlapping(text.as_ptr(), text.len());
    GlobalUnlock(buffer);
    let opened = OpenClipboard(wnd) != 0;
    let stored = opened && EmptyClipboard() != 0 && !SetClipboardData(13, buffer).is_null();
    let error = io::Error::last_os_error();
    if opened {
        CloseClipboard();
    }
    if stored {
        Ok(())
    } else {
        GlobalFree(buffer);
        Err(error)
    }
}

const RUN_KEY: &str = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
const RUN_NAME: &str = "AirMouseCompanion";

fn startup_enabled() -> bool {
    let mut size = 0;
    unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            wide(RUN_KEY).as_ptr(),
            wide(RUN_NAME).as_ptr(),
            RRF_RT_REG_SZ,
            null_mut(),
            null_mut(),
            &mut size,
        ) == 0
            && size > 2
    }
}

fn set_startup(enable: bool) -> io::Result<()> {
    let name = wide(RUN_NAME);
    let key = wide(RUN_KEY);
    let status = unsafe {
        if enable {
            let launcher = env::current_exe()?;
            let command = wide(&format!("\"{}\" --tray --minimized", launcher.display()));
            RegSetKeyValueW(
                HKEY_CURRENT_USER,
                key.as_ptr(),
                name.as_ptr(),
                REG_SZ,
                command.as_ptr().cast(),
                (command.len() * size_of::<u16>()) as u32,
            )
        } else {
            RegDeleteKeyValueW(HKEY_CURRENT_USER, key.as_ptr(), name.as_ptr())
        }
    };
    if status == 0 || (!enable && status == ERROR_FILE_NOT_FOUND) {
        Ok(())
    } else {
        Err(io::Error::from_raw_os_error(status as i32))
    }
}

fn system_dark() -> bool {
    let mut light: u32 = 1;
    let mut length = size_of::<u32>() as u32;
    let path = wide("Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize");
    unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            path.as_ptr(),
            wide("AppsUseLightTheme").as_ptr(),
            RRF_RT_REG_DWORD,
            null_mut(),
            (&mut light as *mut u32).cast(),
            &mut length,
        ) == 0
            && light == 0
    }
}
