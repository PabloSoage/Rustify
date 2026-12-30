//! The little of protobuf's wire format that some of the service's answers need: a message is read as its fields,
//! each with its number. Written by hand so as not to bring a code generator for a handful of numbers.

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Value<'a> {
    Number(u64),
    /// Text, bytes or another message.
    Bytes(&'a [u8]),
    Float(f32),
}

/// The fields of a message, in order; it ends at the first that cannot be read.
pub struct Fields<'a>(pub &'a [u8]);

impl<'a> Fields<'a> {
    fn varint(&mut self) -> Option<u64> {
        let mut value = 0u64;
        for shift in (0..64).step_by(7) {
            let (byte, rest) = self.0.split_first()?;
            self.0 = rest;
            value |= u64::from(byte & 0x7F) << shift;
            if byte & 0x80 == 0 {
                return Some(value);
            }
        }
        None
    }

    fn take(&mut self, length: usize) -> Option<&'a [u8]> {
        let (taken, rest) = self.0.split_at_checked(length)?;
        self.0 = rest;
        Some(taken)
    }
}

impl<'a> Iterator for Fields<'a> {
    type Item = (u64, Value<'a>);

    fn next(&mut self) -> Option<Self::Item> {
        loop {
            let tag = self.varint()?;
            let value = match tag & 7 {
                0 => Value::Number(self.varint()?),
                1 => {
                    self.take(8)?;
                    continue;
                }
                2 => {
                    let length = usize::try_from(self.varint()?).ok()?;
                    Value::Bytes(self.take(length)?)
                }
                5 => Value::Float(f32::from_le_bytes(self.take(4)?.try_into().ok()?)),
                _ => return None,
            };
            return Some((tag >> 3, value));
        }
    }
}

/// Every text or message there is in field `number` of `message`.
pub fn all(message: &[u8], number: u64) -> impl Iterator<Item = &[u8]> {
    Fields(message).filter_map(move |(n, v)| match v {
        Value::Bytes(b) if n == number => Some(b),
        _ => None,
    })
}

pub fn first(message: &[u8], number: u64) -> Option<&[u8]> {
    all(message, number).next()
}

pub fn text(message: &[u8], number: u64) -> Option<&str> {
    first(message, number).and_then(|b| std::str::from_utf8(b).ok())
}

pub fn number(message: &[u8], number: u64) -> Option<u64> {
    Fields(message).find_map(|(n, v)| match v {
        Value::Number(x) if n == number => Some(x),
        _ => None,
    })
}

fn put_varint(mut value: u64, out: &mut Vec<u8>) {
    while value > 0x7F {
        out.push(value as u8 | 0x80);
        value >>= 7;
    }
    out.push(value as u8);
}

pub fn put_number(number: u64, value: u64, out: &mut Vec<u8>) {
    put_varint(number << 3, out);
    put_varint(value, out);
}

pub fn put_bytes(number: u64, bytes: &[u8], out: &mut Vec<u8>) {
    put_varint(number << 3 | 2, out);
    put_varint(bytes.len() as u64, out);
    out.extend_from_slice(bytes);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_is_written_is_read() {
        let mut inside = Vec::new();
        put_bytes(1, "é".as_bytes(), &mut inside);
        let mut out = Vec::new();
        put_number(3, 1_994, &mut out);
        put_bytes(2, &inside, &mut out);
        assert_eq!((number(&out, 3), first(&out, 2).and_then(|m| text(m, 1))), (Some(1_994), Some("é")));
        assert_eq!(number(&out, 2), None);
    }

    #[test]
    fn what_is_cut_ends_and_does_not_break() {
        let mut out = Vec::new();
        put_bytes(1, &[7; 300], &mut out);
        for cut in 0..out.len() {
            assert_eq!(all(&out[..cut], 1).count(), 0);
        }
        assert_eq!(Fields(&[0xFF; 20]).count(), 0);
        assert_eq!(Fields(&[0x0A, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x7F]).count(), 0);
    }
}
