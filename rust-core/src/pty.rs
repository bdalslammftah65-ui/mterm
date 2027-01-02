use crate::term::Term;
use std::ffi::{CStr, CString};
use std::io;
use std::sync::{Arc, Mutex, MutexGuard, atomic::{AtomicBool, AtomicI32, AtomicU32, Ordering::SeqCst}};
use std::thread::JoinHandle;

pub const RUNNING: i32 = i32::MIN;
const MAX_OUT: usize = 256 * 1024;
const READ_BUF: usize = 64 * 1024;

pub fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> { m.lock().unwrap_or_else(|e| e.into_inner()) }

pub struct Shared {
    pub term: Mutex<Term>, pub frame: Mutex<Vec<i32>>, out: Mutex<Vec<u8>>, stop: AtomicBool,
    pub exit: AtomicI32, pub generation: AtomicU32,
}
pub struct Session { fd: i32, pub shared: Arc<Shared>, thread: Option<JoinHandle<()>> }

fn check(r: i32) -> io::Result<i32> { if r < 0 { Err(io::Error::last_os_error()) } else { Ok(r) } }

fn flush(fd: i32, out: &mut Vec<u8>) {
    while !out.is_empty() {
        let n = unsafe { libc::write(fd, out.as_ptr().cast(), out.len()) };
        if n <= 0 { break; }
        out.drain(..n as usize);
    }
    if out.is_empty() && out.capacity() > 64 * 1024 {
        out.shrink_to_fit();
    }
}

impl Session {
    pub fn spawn(shell: &str, home: &str, rows: u16, cols: u16) -> io::Result<Session> {
        let (rows, cols) = (rows.max(2), cols.max(2));
        let c = |s: String| CString::new(s).map_err(|_| io::Error::from(io::ErrorKind::InvalidInput));
        let shell = c(shell.into())?;
        let dir = c(home.into())?;
        let rc_path = format!("{home}/.mkshrc");
        if !std::path::Path::new(&rc_path).exists() {
            let _ = std::fs::write(&rc_path, "PS1='$([ \"$PWD\" = \"$HOME\" ] && echo \"~\" || echo \"${PWD##*/}\") $ '\n");
        }
        let env = [c("TERM=xterm-256color".into())?, c("COLORTERM=truecolor".into())?,
            c(format!("HOME={home}"))?, c(format!("TMPDIR={home}"))?, c(format!("ENV={rc_path}"))?,
            c("LANG=en_US.UTF-8".into())?, c("PATH=/system/bin:/system/xbin".into())?,
            c("ANDROID_ROOT=/system".into())?, c("ANDROID_DATA=/data".into())?];
        let mut envp: Vec<*const libc::c_char> = env.iter().map(|s| s.as_ptr()).collect();
        envp.push(std::ptr::null());
        let argv = [shell.as_ptr(), std::ptr::null()];

        let (fd, pid) = unsafe {
            let fd = check(libc::posix_openpt(libc::O_RDWR | libc::O_NOCTTY | libc::O_CLOEXEC))?;
            let mut name = [0 as libc::c_char; 128];
            if libc::grantpt(fd) != 0 || libc::unlockpt(fd) != 0
                || libc::ptsname_r(fd, name.as_mut_ptr(), name.len()) != 0 {
                let e = io::Error::last_os_error(); libc::close(fd); return Err(e);
            }
            let slave = CStr::from_ptr(name.as_ptr()).to_owned();
            set_size(fd, rows, cols);
            let pid = libc::fork();
            if pid < 0 { let e = io::Error::last_os_error(); libc::close(fd); return Err(e); }
            if pid == 0 {
                for sig in [libc::SIGINT, libc::SIGQUIT, libc::SIGTSTP, libc::SIGTTIN,
                    libc::SIGTTOU, libc::SIGCHLD, libc::SIGHUP, libc::SIGPIPE, libc::SIGTERM] {
                    libc::signal(sig, libc::SIG_DFL);
                }
                let mut set: libc::sigset_t = std::mem::zeroed();
                libc::sigemptyset(&mut set);
                libc::sigprocmask(libc::SIG_SETMASK, &set, std::ptr::null_mut());
                if libc::setsid() < 0 { libc::_exit(126); }
                let s = libc::open(slave.as_ptr(), libc::O_RDWR);
                if s < 0 { libc::_exit(126); }
                if libc::ioctl(s, libc::TIOCSCTTY as _, 0) < 0 { libc::_exit(126); }
                for i in 0..3 { libc::dup2(s, i); }
                if s > 2 { libc::close(s); }
                libc::chdir(dir.as_ptr());
                libc::execve(shell.as_ptr(), argv.as_ptr(), envp.as_ptr());
                libc::_exit(127);
            }
            libc::fcntl(fd, libc::F_SETFL, libc::O_NONBLOCK);
            (fd, pid)
        };

        let shared = Arc::new(Shared {
            term: Mutex::new(Term::new(rows as usize, cols as usize)), frame: Mutex::new(Vec::new()),
            out: Mutex::new(Vec::new()), stop: AtomicBool::new(false),
            exit: AtomicI32::new(RUNNING), generation: AtomicU32::new(1),
        });
        let s = shared.clone();
        let thread = std::thread::spawn(move || read_loop(fd, pid, &s));
        Ok(Session { fd, shared, thread: Some(thread) })
    }
    pub fn write(&self, data: &[u8]) {
        let mut out = lock(&self.shared.out);
        if out.len() < MAX_OUT { out.extend_from_slice(data); }
        flush(self.fd, &mut out);
    }
    pub fn resize(&self, rows: u16, cols: u16) {
        let (rows, cols) = (rows.max(2), cols.max(2));
        lock(&self.shared.term).resize(rows as usize, cols as usize);
        set_size(self.fd, rows, cols);
        self.shared.generation.fetch_add(1, SeqCst);
    }
}
impl Drop for Session {
    fn drop(&mut self) {
        self.shared.stop.store(true, SeqCst);
        if let Some(t) = self.thread.take() { let _ = t.join(); }
        unsafe { libc::close(self.fd); }
    }
}
fn set_size(fd: i32, rows: u16, cols: u16) {
    let ws = libc::winsize { ws_row: rows, ws_col: cols, ws_xpixel: 0, ws_ypixel: 0 };
    unsafe { libc::ioctl(fd, libc::TIOCSWINSZ as _, &ws); }
}
fn read_loop(fd: i32, pid: i32, s: &Shared) {
    let mut parser = vte::Parser::new();
    let mut buf = vec![0u8; READ_BUF];
    let mut status = 0;
    let mut dead = false;
    loop {
        if s.stop.load(SeqCst) {
            unsafe {
                let fg = libc::tcgetpgrp(fd);
                if fg > 0 { libc::kill(-fg, libc::SIGHUP); }
                if !dead { libc::kill(-pid, libc::SIGKILL); libc::waitpid(pid, &mut status, 0); }
            }
            return;
        }
        let want_out = !lock(&s.out).is_empty();
        let mut p = libc::pollfd { fd, events: libc::POLLIN | if want_out { libc::POLLOUT } else { 0 }, revents: 0 };
        unsafe { libc::poll(&mut p, 1, 30); }
        let n = unsafe { libc::read(fd, buf.as_mut_ptr().cast(), buf.len()) };
        if n > 0 {
            let reply = {
                let mut t = lock(&s.term);
                for &b in &buf[..n as usize] { parser.advance(&mut *t, b); }
                std::mem::take(&mut t.reply)
            };
            if !reply.is_empty() { lock(&s.out).extend(reply); }
            s.generation.fetch_add(1, SeqCst);
        }
        flush(fd, &mut lock(&s.out));
        if !dead && unsafe { libc::waitpid(pid, &mut status, libc::WNOHANG) } == pid {
            dead = true;
            let code = if libc::WIFSIGNALED(status) { -libc::WTERMSIG(status) } else { libc::WEXITSTATUS(status) };
            s.exit.store(code, SeqCst);
        }
        if dead && n <= 0 { return; }
        if n <= 0 && p.revents & (libc::POLLHUP | libc::POLLERR) != 0 {
            std::thread::sleep(std::time::Duration::from_millis(30));
        }
    }
}
