use std::{
    ffi::c_void,
    net::SocketAddrV4,
    ptr::null,
    sync::{atomic::Ordering, mpsc, Arc},
    time::Duration,
};

use windows_sys::Win32::NetworkManagement::Dns::*;

use crate::Agent;

// Accepted asynchronous requests retain their WinDNS buffers until completion.
const DNS_REQUEST_PENDING: u32 = 9506;

pub fn run(address: SocketAddrV4, agent: Arc<Agent>) {
    if address.ip().is_loopback() {
        return;
    }
    let computer = std::env::var("COMPUTERNAME").unwrap_or_else(|_| "Windows".into());
    let host: String = computer
        .chars()
        .filter(|ch| ch.is_ascii_alphanumeric() || *ch == '-')
        .take(32)
        .collect();
    let host = if host.is_empty() { "Windows" } else { &host };
    let service = wide(&format!("{host}._airmouse._udp.local"));
    let hostname = wide(&format!("{host}.local"));
    let ip = u32::from_ne_bytes(address.ip().octets());
    unsafe {
        let instance = DnsServiceConstructInstance(
            service.as_ptr(),
            hostname.as_ptr(),
            &ip,
            null(),
            address.port(),
            0,
            0,
            0,
            null(),
            null(),
        );
        if instance.is_null() {
            return;
        }
        match request(instance, false) {
            Some(0) => {
                while !agent.stop.load(Ordering::Relaxed) {
                    std::thread::park_timeout(Duration::from_millis(300));
                }
                if request(instance, true).is_some() {
                    DnsServiceFreeInstance(instance);
                }
            }
            Some(_) => DnsServiceFreeInstance(instance),
            None => { /* An outstanding request owns these buffers until the process exits. */ }
        }
    }
}

unsafe fn request(instance: *mut DNS_SERVICE_INSTANCE, unregister: bool) -> Option<u32> {
    let (sender, receiver) = mpsc::channel::<u32>();
    let owner = Box::into_raw(Box::new((sender, instance as usize)));
    let request = Box::new(DNS_SERVICE_REGISTER_REQUEST {
        Version: DNS_QUERY_REQUEST_VERSION1,
        InterfaceIndex: 0,
        pServiceInstance: instance,
        pRegisterCompletionCallback: Some(completed),
        pQueryContext: owner.cast(),
        hCredentials: std::ptr::null_mut(),
        unicastEnabled: 0,
    });
    let immediate = if unregister {
        DnsServiceDeRegister(&*request, std::ptr::null_mut())
    } else {
        DnsServiceRegister(&*request, std::ptr::null_mut())
    };
    if immediate != DNS_REQUEST_PENDING {
        drop(Box::from_raw(owner));
        return Some(immediate);
    }
    match receiver.recv_timeout(Duration::from_secs(2)) {
        Ok(status) => Some(status),
        Err(_) => {
            Box::leak(request);
            None
        }
    }
}

unsafe extern "system" fn completed(
    status: u32,
    context: *const c_void,
    instance: *const DNS_SERVICE_INSTANCE,
) {
    let owner = Box::from_raw(context as *mut (mpsc::Sender<u32>, usize));
    if !instance.is_null() && instance as usize != owner.1 {
        DnsServiceFreeInstance(instance);
    }
    let _ = owner.0.send(status);
}

fn wide(value: &str) -> Vec<u16> {
    value.encode_utf16().chain(Some(0)).collect()
}
