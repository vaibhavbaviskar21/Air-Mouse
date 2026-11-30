#![cfg(windows)]
#![cfg_attr(feature = "windows-gui", windows_subsystem = "windows")]

mod companion;
mod discovery;
mod input;
mod keyboard;
mod wire;

use std::{
    io,
    net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4, UdpSocket},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use chacha20poly1305::{ChaCha20Poly1305, KeyInit};
use rand::{rngs::OsRng, RngCore};
use windows_sys::Win32::System::Console::{SetConsoleCtrlHandler, CTRL_BREAK_EVENT, CTRL_C_EVENT};
use windows_sys::Win32::System::Threading::{
    GetCurrentThread, SetThreadPriority, THREAD_PRIORITY_ABOVE_NORMAL,
};

const TIMEOUT: Duration = Duration::from_millis(500);
const AUTOMATIC_PORTS: std::ops::RangeInclusive<u16> = 43160..=43169;
const USAGE: &str = "Usage: jadoo-agent [--tray] [--minimized] [private IPv4:port]";
static CONSOLE_STOP: AtomicBool = AtomicBool::new(false);

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Status {
    pub pairing_code: String,
    pub phone: Option<SocketAddr>,
    pub online: bool,
    pub accepted: u64,
    pub gaps: u64,
    pub latency: Option<(i32, i32, i32)>,
    pub error: Option<String>,
}

#[derive(Default)]
pub struct Agent {
    pub status: Mutex<Status>,
    pub paused: AtomicBool,
    pub rotate: AtomicBool,
    pub stop: AtomicBool,
}

unsafe extern "system" fn stop(event: u32) -> i32 {
    if matches!(event, CTRL_C_EVENT | CTRL_BREAK_EVENT) {
        CONSOLE_STOP.store(true, Ordering::Relaxed);
        return 1;
    }
    0
}

fn main() -> io::Result<()> {
    let arguments: Vec<_> = std::env::args().skip(1).collect();
    let tray = cfg!(feature = "windows-gui")
        || arguments.is_empty()
        || arguments
            .iter()
            .any(|arg| matches!(arg.as_str(), "--tray" | "--minimized"));
    let result = launch(&arguments, tray);
    if tray {
        if let Err(error) = &result {
            companion::show_start_error(&error.to_string());
        }
    }
    result
}

fn launch(arguments: &[String], tray: bool) -> io::Result<()> {
    let mut minimized = false;
    let mut address = None;
    for argument in arguments {
        match argument.as_str() {
            "--tray" => {}
            "--minimized" => minimized = true,
            _ if address.is_none() => {
                address = Some(
                    argument
                        .parse::<SocketAddrV4>()
                        .ok()
                        .filter(|address| local(*address.ip()) && address.port() != 0)
                        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, USAGE))?,
                );
            }
            _ => return Err(io::Error::new(io::ErrorKind::InvalidInput, USAGE)),
        }
    }
    if address.is_none() && tray && companion::reuse_window(minimized) {
        return Ok(());
    }
    let (socket, address) = if let Some(explicit) = address {
        (UdpSocket::bind(explicit)?, explicit)
    } else {
        bind_automatic()?
    };
    socket.set_read_timeout(Some(Duration::from_millis(100)))?;
    let agent = Arc::new(Agent::default());
    let cipher = new_pairing(&agent, address)?;
    if !tray {
        if unsafe { SetConsoleCtrlHandler(Some(stop), 1) } == 0 {
            return Err(io::Error::last_os_error());
        }
        let status = agent.status.lock().unwrap();
        println!(
            "Listening on {address}\nOne-time connection code: {}",
            status.pairing_code
        );
        drop(status);
        return receive(socket, address, cipher, &agent, true);
    }

    let worker_agent = Arc::clone(&agent);
    let worker = std::thread::spawn(move || {
        if let Err(error) = receive(socket, address, cipher, &worker_agent, false) {
            let mut status = worker_agent.status.lock().unwrap();
            status.online = false;
            status.error = Some(error.to_string());
        }
    });
    let discovery_agent = Arc::clone(&agent);
    let registration = std::thread::spawn(move || discovery::run(address, discovery_agent));
    let result = companion::run(Arc::clone(&agent), address, minimized);
    agent.stop.store(true, Ordering::Relaxed);
    let _ = worker.join();
    registration.thread().unpark();
    let _ = registration.join();
    result
}

fn bind_automatic() -> io::Result<(UdpSocket, SocketAddrV4)> {
    // UDP connect selects a route without transmitting a probe packet.
    let route = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0))?;
    route
        .connect((Ipv4Addr::new(192, 0, 2, 1), 9))
        .map_err(|_| no_private_network())?;
    let SocketAddr::V4(local_address) = route.local_addr()? else {
        return Err(no_private_network());
    };
    let ip = *local_address.ip();
    if !ip.is_private() {
        return Err(no_private_network());
    }
    for port in AUTOMATIC_PORTS {
        let address = SocketAddrV4::new(ip, port);
        match UdpSocket::bind(address) {
            Ok(socket) => return Ok((socket, address)),
            Err(error) if error.kind() == io::ErrorKind::AddrInUse => continue,
            Err(error) => return Err(error),
        }
    }
    Err(io::Error::new(
        io::ErrorKind::AddrInUse,
        "All air. receiver ports are in use. Close another receiver and try again.",
    ))
}

fn no_private_network() -> io::Error {
    io::Error::new(io::ErrorKind::AddrNotAvailable,
        "Connect this PC to a private IPv4 network, then open air. again. To choose a different adapter, launch with --tray and its private IPv4 address and port.")
}

fn new_pairing(agent: &Agent, address: SocketAddrV4) -> io::Result<ChaCha20Poly1305> {
    let mut code = [0; 38];
    code[..4].copy_from_slice(&address.ip().octets());
    code[4..6].copy_from_slice(&address.port().to_le_bytes());
    OsRng
        .try_fill_bytes(&mut code[6..])
        .map_err(io::Error::other)?;
    let cipher = ChaCha20Poly1305::new_from_slice(&code[6..]).expect("32-byte key");
    *agent.status.lock().unwrap() = Status {
        pairing_code: URL_SAFE_NO_PAD.encode(code),
        ..Status::default()
    };
    Ok(cipher)
}

fn receive(
    socket: UdpSocket,
    address: SocketAddrV4,
    mut cipher: ChaCha20Poly1305,
    agent: &Agent,
    console: bool,
) -> io::Result<()> {
    unsafe {
        SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_ABOVE_NORMAL);
    }
    let mut mouse = input::Mouse::default();
    let mut keyboard = keyboard::Keyboard::default();
    let mut last_sequence = 0;
    let mut last_seen: Option<Instant> = None;
    let mut peer = None;
    let mut accepted = 0;
    let mut gaps = 0;
    let mut reported = Instant::now();
    let mut was_paused = false;
    let mut blocked_buttons = 0;
    let mut command_result = (0, false);
    let mut bytes = [0; 512];
    while !agent.stop.load(Ordering::Relaxed) && !CONSOLE_STOP.load(Ordering::Relaxed) {
        if agent.rotate.swap(false, Ordering::AcqRel) {
            mouse.release()?;
            keyboard.release()?;
            cipher = new_pairing(agent, address)?;
            last_sequence = 0;
            last_seen = None;
            peer = None;
            accepted = 0;
            gaps = 0;
            blocked_buttons = 0;
            command_result = (0, false);
        }
        let paused = agent.paused.load(Ordering::Relaxed);
        if paused && !was_paused {
            blocked_buttons = mouse.held_buttons();
            mouse.release()?;
            let _ = keyboard.release();
        }
        was_paused = paused;
        if last_seen.is_some_and(|seen| seen.elapsed() >= TIMEOUT) && !paused {
            mouse.release()?;
            let _ = keyboard.release();
        }
        // Background phones send a probe each second. Release held input sooner
        // than the presence timeout so the companion stays stable between probes.
        if last_seen.is_some_and(|seen| seen.elapsed() >= Duration::from_secs(3)) {
            last_seen = None;
            let mut status = agent.status.lock().unwrap();
            status.online = false;
            status.latency = None;
        }
        let (len, source) = match socket.recv_from(&mut bytes) {
            Ok(result) => result,
            Err(error)
                if matches!(
                    error.kind(),
                    io::ErrorKind::WouldBlock
                        | io::ErrorKind::TimedOut
                        | io::ErrorKind::ConnectionReset
                ) =>
            {
                continue
            }
            Err(error) if error.raw_os_error() == Some(10040) => continue,
            Err(error) => return Err(error),
        };
        if !matches!(source.ip(), IpAddr::V4(ip) if local(ip) && ip.is_loopback() == address.ip().is_loopback())
            || peer.is_some_and(|(endpoint, _)| endpoint != source)
        {
            continue;
        }
        let Some(packet) = wire::Packet::decode(&bytes[..len], &cipher) else {
            continue;
        };
        if packet.sequence <= last_sequence || peer.is_some_and(|(_, salt)| salt != packet.salt) {
            continue;
        }
        if packet.kind == wire::COMMAND {
            if peer.is_none() {
                continue;
            }
            let Some(command) = keyboard::Command::decode(&packet.body) else {
                continue;
            };
            if command.number > command_result.0 {
                let active = last_seen.is_some_and(|seen| seen.elapsed() < TIMEOUT);
                let applied = (active && !paused || command.operation == keyboard::RELEASE)
                    && keyboard.apply(&command).is_ok();
                command_result = (command.number, applied);
            }
            let accepted = command_result == (command.number, true);
            let _ = socket.send_to(&packet.ack(&cipher, command.number, accepted), source);
        } else if packet.kind == wire::REPORT {
            if peer.is_none() {
                continue;
            }
            let [p50, p99, count, _] = packet.state.totals;
            if (0..=60_000_000).contains(&p50)
                && (p50..=60_000_000).contains(&p99)
                && (1..=120).contains(&count)
            {
                agent.status.lock().unwrap().latency = Some((p50, p99, count));
            }
        } else if paused {
            blocked_buttons = packet.state.buttons;
            mouse.rebase(packet.state);
        } else {
            if last_seen.is_none_or(|seen| seen.elapsed() >= TIMEOUT) {
                mouse.release()?;
                mouse.rebase(packet.state);
            }
            blocked_buttons &= packet.state.buttons;
            mouse.apply(wire::State {
                buttons: packet.state.buttons & !blocked_buttons,
                ..packet.state
            })?;
        }
        if last_sequence != 0 {
            gaps += u64::from(packet.sequence - last_sequence - 1);
        }
        accepted += 1;
        last_sequence = packet.sequence;
        let resumed = last_seen.is_none();
        // RTT reports carry statistics only. They must not keep held input alive.
        let pointer_snapshot = matches!(packet.kind, wire::MOTION | wire::PING);
        if pointer_snapshot {
            last_seen = Some(Instant::now());
        }
        if peer.replace((source, packet.salt)).is_none() && console {
            println!("Phone connected from {source}");
        }
        if (resumed && pointer_snapshot) || reported.elapsed() >= Duration::from_secs(1) {
            let mut status = agent.status.lock().unwrap();
            status.phone = Some(source);
            status.online = last_seen.is_some();
            status.accepted = accepted;
            status.gaps = gaps;
            reported = Instant::now();
        }
        if packet.kind == wire::PING {
            let _ = socket.send_to(&packet.pong(&cipher, paused), source);
        }
    }
    keyboard.release().and(mouse.release())
}

fn local(ip: Ipv4Addr) -> bool {
    ip.is_private() || ip.is_loopback()
}
