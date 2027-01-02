use std::collections::VecDeque;
use vte::{Params, Perform};

pub const FLAG_INV: u8 = 1;
pub const FLAG_BOLD: u8 = 2;
pub const FLAG_UNDERLINE: u8 = 4;

#[derive(Clone, Copy)]
pub struct Cell { pub c: char, pub fg: u32, pub bg: u32, pub flags: u8 }
const BLANK: Cell = Cell { c: ' ', fg: 0, bg: 0, flags: 0 };
const HISTORY: usize = 1000;

pub struct Term {
    pub rows: usize, pub cols: usize, pub x: usize, pub y: usize,
    pub screen: VecDeque<Vec<Cell>>, pub history: VecDeque<Vec<Cell>>,
    pub reply: Vec<u8>, pub app_cursor: bool, pen: Cell, top: usize, bot: usize,
    saved: (usize, usize), alt: Option<(VecDeque<Vec<Cell>>, usize, usize)>,
}

fn indexed(n: u16) -> u32 {
    const B: [u32; 16] = [
        0x000000, 0xf15c5c, 0x26d98a, 0xf5e847, 0x4b9eff, 0xd878d8, 0x2cc8e8, 0xe8e8e8,
        0x7a7a7a, 0xff7b7b, 0x4df0a4, 0xfff475, 0x73b6ff, 0xeb99eb, 0x5ce1ff, 0xffffff,
    ];
    let n = n.min(255) as u32;
    let rgb = match n {
        0..=15 => B[n as usize],
        16..=231 => {
            let v = |i: u32| if i == 0 { 0 } else { 55 + i * 40 };
            let m = n - 16;
            v(m / 36) << 16 | v(m / 6 % 6) << 8 | v(m % 6)
        }
        _ => (8 + (n - 232) * 10) * 0x010101,
    };
    0xff00_0000 | rgb
}

impl Term {
    pub fn new(rows: usize, cols: usize) -> Self {
        let mut screen = VecDeque::with_capacity(rows);
        for _ in 0..rows { screen.push_back(vec![BLANK; cols]); }
        Term {
            rows, cols, x: 0, y: 0, screen, history: VecDeque::new(),
            reply: Vec::new(), app_cursor: false, pen: BLANK,
            top: 0, bot: rows - 1, saved: (0, 0), alt: None,
        }
    }
    pub fn resize(&mut self, rows: usize, cols: usize) {
        while self.screen.len() > rows {
            if self.y >= rows {
                if let Some(l) = self.screen.pop_front() {
                    if self.alt.is_none() { self.push_history(l); }
                }
                self.y -= 1;
            } else { self.screen.pop_back(); }
        }
        while self.screen.len() < rows { self.screen.push_back(vec![BLANK; cols]); }
        for l in &mut self.screen { l.resize(cols, BLANK); }
        if let Some((s, _, _)) = &mut self.alt {
            while s.len() > rows { s.pop_back(); }
            while s.len() < rows { s.push_back(vec![BLANK; cols]); }
            for l in s { l.resize(cols, BLANK); }
        }
        self.rows = rows; self.cols = cols; self.top = 0; self.bot = rows - 1;
        self.x = self.x.min(cols - 1); self.y = self.y.min(rows - 1);
    }
    fn push_history(&mut self, l: Vec<Cell>) {
        if self.history.len() == HISTORY { self.history.pop_front(); }
        self.history.push_back(l);
    }
    fn reset_row(row: &mut Vec<Cell>, cols: usize, blank: Cell) {
        if row.len() != cols { row.resize(cols, blank); }
        row.fill(blank);
    }
    fn blank(&self) -> Cell { Cell { bg: self.pen.bg, ..BLANK } }
    fn scroll_up(&mut self, from: usize, n: usize) {
        let blank = self.blank();
        let cols = self.cols;
        let full = from == 0 && self.bot + 1 == self.rows;
        for _ in 0..n.min(self.rows) {
            if full {
                let mut l = self.screen.pop_front().unwrap_or_else(|| vec![blank; cols]);
                if self.alt.is_none() {
                    if self.history.len() >= HISTORY {
                        let mut recycled = self.history.pop_front().unwrap_or_else(|| vec![blank; cols]);
                        self.history.push_back(l);
                        Self::reset_row(&mut recycled, cols, blank);
                        self.screen.push_back(recycled);
                    } else {
                        self.history.push_back(l);
                        self.screen.push_back(vec![blank; cols]);
                    }
                } else {
                    Self::reset_row(&mut l, cols, blank);
                    self.screen.push_back(l);
                }
            } else if let Some(mut l) = self.screen.remove(from) {
                Self::reset_row(&mut l, cols, blank);
                self.screen.insert(self.bot, l);
            }
        }
    }
    fn scroll_down(&mut self, from: usize, n: usize) {
        let blank = self.blank();
        let cols = self.cols;
        for _ in 0..n.min(self.rows) {
            if let Some(mut l) = self.screen.remove(self.bot) {
                Self::reset_row(&mut l, cols, blank);
                self.screen.insert(from, l);
            }
        }
    }
    fn linefeed(&mut self) {
        if self.y == self.bot { self.scroll_up(self.top, 1) } else if self.y + 1 < self.rows { self.y += 1 }
    }
    fn erase(&mut self, row: usize, a: usize, b: usize) {
        let blank = self.blank();
        let b = b.min(self.cols);
        self.screen[row][a.min(b)..b].fill(blank);
    }
    fn sgr(&mut self, p: &[u16]) {
        let mut i = 0;
        while i < p.len() {
            let n = p[i];
            match n {
                0 => self.pen = BLANK,
                1 => self.pen.flags |= FLAG_BOLD,
                4 => self.pen.flags |= FLAG_UNDERLINE,
                7 => self.pen.flags |= FLAG_INV,
                22 => self.pen.flags &= !FLAG_BOLD,
                24 => self.pen.flags &= !FLAG_UNDERLINE,
                27 => self.pen.flags &= !FLAG_INV,
                30..=37 => self.pen.fg = indexed(n - 30),
                90..=97 => self.pen.fg = indexed(n - 82),
                40..=47 => self.pen.bg = indexed(n - 40),
                100..=107 => self.pen.bg = indexed(n - 92),
                39 => self.pen.fg = 0,
                49 => self.pen.bg = 0,
                38 | 48 => {
                    let color = match p.get(i + 1) {
                        Some(5) => { let c = p.get(i + 2).map(|&v| indexed(v)); i += 2; c }
                        Some(2) if i + 4 < p.len() => {
                            let v = |k: usize| (p[i + k] & 255) as u32;
                            let c = 0xff00_0000 | v(2) << 16 | v(3) << 8 | v(4);
                            i += 4; Some(c)
                        }
                        _ => None,
                    };
                    if let Some(c) = color { if n == 38 { self.pen.fg = c } else { self.pen.bg = c } }
                }
                _ => {}
            }
            i += 1;
        }
    }
    fn set_alt(&mut self, on: bool) {
        if on && self.alt.is_none() {
            let mut blank = VecDeque::with_capacity(self.rows);
            for _ in 0..self.rows { blank.push_back(vec![BLANK; self.cols]); }
            self.alt = Some((std::mem::replace(&mut self.screen, blank), self.x, self.y));
        } else if !on {
            if let Some((s, x, y)) = self.alt.take() {
                self.screen = s; self.x = x.min(self.cols - 1); self.y = y.min(self.rows - 1);
            }
        }
    }
}

impl Perform for Term {
    fn print(&mut self, c: char) {
        if self.x >= self.cols { self.x = 0; self.linefeed(); }
        self.screen[self.y][self.x] = Cell { c, ..self.pen };
        self.x += 1;
    }
    fn execute(&mut self, b: u8) {
        match b {
            8 => self.x = self.x.min(self.cols - 1).saturating_sub(1),
            9 => self.x = ((self.x / 8 + 1) * 8).min(self.cols - 1),
            10..=12 => self.linefeed(),
            13 => self.x = 0,
            _ => {}
        }
    }
    fn csi_dispatch(&mut self, params: &Params, inter: &[u8], _: bool, action: char) {
        let p: Vec<u16> = params.iter().flat_map(|s| s.iter().copied()).collect();
        let raw = p.first().copied().unwrap_or(0) as usize;
        let n = raw.max(1);
        let arg2 = (p.get(1).copied().unwrap_or(0) as usize).max(1);
        if inter.first() == Some(&b'?') {
            if action == 'h' || action == 'l' {
                let on = action == 'h';
                if p.contains(&1) { self.app_cursor = on; }
                if p.iter().any(|&v| v == 1049 || v == 47 || v == 1047) { self.set_alt(on); }
            }
            return;
        }
        if !inter.is_empty() { return; }
        let (w, h) = (self.cols, self.rows);
        self.x = self.x.min(w - 1);
        match action {
            'A' => self.y = self.y.saturating_sub(n),
            'B' => self.y = (self.y + n).min(h - 1),
            'C' => self.x = (self.x + n).min(w - 1),
            'D' => self.x = self.x.saturating_sub(n),
            'G' => self.x = (n - 1).min(w - 1),
            'd' => self.y = (n - 1).min(h - 1),
            'H' | 'f' => { self.y = (n - 1).min(h - 1); self.x = (arg2 - 1).min(w - 1); }
            'J' => {
                let (a, b) = match raw { 0 => (self.y + 1, h), 1 => (0, self.y), _ => (0, h) };
                for r in a..b { self.erase(r, 0, w) }
                if raw == 0 { self.erase(self.y, self.x, w) }
                if raw == 1 { self.erase(self.y, 0, self.x + 1) }
                if raw == 3 { self.history.clear(); self.history.shrink_to_fit(); }
            }
            'K' => match raw {
                0 => self.erase(self.y, self.x, w),
                1 => self.erase(self.y, 0, self.x + 1),
                _ => self.erase(self.y, 0, w),
            },
            '@' => for _ in 0..n.min(w) { let b = self.blank(); self.screen[self.y].insert(self.x, b); self.screen[self.y].pop(); },
            'P' => for _ in 0..n.min(w - self.x) { let b = self.blank(); self.screen[self.y].remove(self.x); self.screen[self.y].push(b); },
            'X' => self.erase(self.y, self.x, self.x + n),
            'L' if self.y >= self.top && self.y <= self.bot => self.scroll_down(self.y, n),
            'M' if self.y >= self.top && self.y <= self.bot => {
                let blank = self.blank();
                for _ in 0..n.min(h) {
                    if let Some(mut l) = self.screen.remove(self.y) {
                        Self::reset_row(&mut l, w, blank);
                        self.screen.insert(self.bot, l);
                    }
                }
            }
            'S' => self.scroll_up(self.top, n),
            'T' => self.scroll_down(self.top, n),
            'r' => {
                let b = if p.get(1).copied().unwrap_or(0) == 0 { h } else { arg2.min(h) };
                if n < b { self.top = n - 1; self.bot = b - 1; self.x = 0; self.y = 0; }
            }
            'm' => if p.is_empty() { self.sgr(&[0]) } else { self.sgr(&p) },
            'n' if raw == 6 => self.reply.extend(format!("\x1b[{};{}R", self.y + 1, self.x + 1).bytes()),
            'c' => self.reply.extend_from_slice(b"\x1b[?62;22c"),
            _ => {}
        }
    }
    fn esc_dispatch(&mut self, inter: &[u8], _: bool, b: u8) {
        if !inter.is_empty() { return; }
        match b {
            b'7' => self.saved = (self.x, self.y),
            b'8' => { self.x = self.saved.0.min(self.cols - 1); self.y = self.saved.1.min(self.rows - 1); }
            b'D' => self.linefeed(),
            b'E' => { self.x = 0; self.linefeed() }
            b'M' => if self.y == self.top { self.scroll_down(self.top, 1) } else { self.y = self.y.saturating_sub(1) },
            b'c' => { self.set_alt(false); *self = Term::new(self.rows, self.cols) }
            _ => {}
        }
    }
}
