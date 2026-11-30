use chacha20poly1305::{aead::AeadInPlace, ChaCha20Poly1305, Nonce, Tag};

pub const SIZE: usize = 50;
pub const MOTION: u8 = 1;
pub const PING: u8 = 2;
pub const PONG: u8 = 3;
pub const REPORT: u8 = 4;
pub const COMMAND: u8 = 5;
const ACK: u8 = 6;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct State {
    pub totals: [i32; 4],
    pub buttons: u8,
}

pub struct Packet {
    pub kind: u8,
    pub salt: u64,
    pub sequence: u32,
    pub state: State,
    pub body: [u8; 18],
}

fn nonce(salt: u64, sequence: u32, reply: bool) -> Nonce {
    let mut bytes = [0; 12];
    bytes[..8].copy_from_slice(&salt.to_le_bytes());
    bytes[8..].copy_from_slice(&(sequence | (u32::from(reply) << 31)).to_le_bytes());
    bytes.into()
}

fn read_u32(bytes: &[u8]) -> u32 {
    u32::from_le_bytes(bytes.try_into().unwrap())
}

impl Packet {
    pub fn decode(bytes: &[u8], cipher: &ChaCha20Poly1305) -> Option<Self> {
        if bytes.len() != SIZE || bytes[..2] != [0xa5, 1] || bytes[3] != 0 {
            return None;
        }
        let kind = bytes[2];
        if !matches!(kind, MOTION | PING | REPORT | COMMAND) {
            return None;
        }
        let sequence = read_u32(&bytes[8..12]);
        if !(1..=0x7fff_ffff).contains(&sequence) {
            return None;
        }
        let salt = u64::from(read_u32(&bytes[4..8])) | (u64::from(read_u32(&bytes[12..16])) << 32);
        let mut body: [u8; 18] = bytes[16..34].try_into().ok()?;
        cipher
            .decrypt_in_place_detached(
                &nonce(salt, sequence, false),
                &bytes[..16],
                &mut body,
                Tag::from_slice(&bytes[34..]),
            )
            .ok()?;
        if kind != COMMAND && (body[16] & !3 != 0 || body[17] != 0) {
            return None;
        }
        let mut totals = [0; 4];
        for (total, chunk) in totals.iter_mut().zip(body[..16].chunks_exact(4)) {
            *total = read_u32(chunk) as i32;
        }
        Some(Self {
            kind,
            sequence,
            salt,
            state: State {
                totals,
                buttons: body[16],
            },
            body,
        })
    }

    pub fn pong(&self, cipher: &ChaCha20Poly1305, paused: bool) -> [u8; SIZE] {
        let mut payload = [0; 18];
        payload[0] = u8::from(paused);
        payload[1] = 1;
        self.reply(cipher, PONG, payload)
    }

    pub fn ack(&self, cipher: &ChaCha20Poly1305, number: u32, accepted: bool) -> [u8; SIZE] {
        let mut payload = [0; 18];
        payload[..4].copy_from_slice(&number.to_le_bytes());
        payload[4] = u8::from(accepted);
        self.reply(cipher, ACK, payload)
    }

    fn reply(&self, cipher: &ChaCha20Poly1305, kind: u8, payload: [u8; 18]) -> [u8; SIZE] {
        let mut bytes = [0; SIZE];
        bytes[..3].copy_from_slice(&[0xa5, 1, kind]);
        bytes[4..8].copy_from_slice(&(self.salt as u32).to_le_bytes());
        bytes[8..12].copy_from_slice(&self.sequence.to_le_bytes());
        bytes[12..16].copy_from_slice(&((self.salt >> 32) as u32).to_le_bytes());
        let (header, rest) = bytes.split_at_mut(16);
        let (body, tag) = rest.split_at_mut(18);
        body.copy_from_slice(&payload);
        let auth = cipher
            .encrypt_in_place_detached(&nonce(self.salt, self.sequence, true), header, body)
            .expect("fixed packet length is supported");
        tag.copy_from_slice(&auth);
        bytes
    }
}
