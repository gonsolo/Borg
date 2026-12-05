// SPDX-License-Identifier: GPL-2.0 or MIT

//! Borg GPU: DRM driver. Userspace (Mesa borgvk) writes command streams into buffer objects and
//! submits them through the command processor's ring (docs/B17); a fence's interrupt wakes the
//! waiters. Buffer objects come from the rest of Borg's window, the device tree's `memory-region`,
//! at an address Borg reads. For bring-up, register writes (validated against the register map
//! generated from borg.rdl) and word access to the carve-out's fixed layout stay. The HDMI
//! scan-out is a KMS display: its descriptor, in the carve-out, points at the framebuffer.

mod reg_map;

use kernel::{
    device::Core,
    devres::Devres,
    bindings,
    device::{Bound, Device},
    drm::{self, gem::{dma, BaseObject}, ioctl, kms},
    io::{mem::IoMem, Io},
    irq::{self, IrqReturn},
    new_condvar, new_mutex,
    of, platform,
    prelude::*,
    sync::{aref::ARef, CondVar, CondVarTimeoutResult, Mutex},
    time::msecs_to_jiffies,
    uaccess::{UserPtr, UserSlice},
    uapi,
};

const ABI: u32 = 3;
const MAX_WRITES: u32 = 4096;
const CHUNK: usize = 512;
const MAX_BO: u64 = 1 << 30;

struct BorgDrmDriver;
type BorgDrmDevice<Ctx = drm::Registered> = drm::Device<BorgDrmDriver, Ctx>;

struct BorgPlatformDriver;

#[pin_data(PinnedDrop)]
struct BorgPlatformDriverData {
    _device: ARef<BorgDrmDevice>,
}

#[pin_data]
struct BorgDeviceData {
    #[pin]
    cp: irq::ThreadedRegistration<Cp>,
    mem: Devres<IoMem<'static>>,
    #[pin]
    display: kms::SimpleDisplay<BorgDrmDriver, BorgDisplay>,
}

// The scan-out (MigScanout): its descriptor at Borg's BORG_SCANOUT_SPI in the carve-out, and the
// DDR3's address for the CPU, as the descriptor counts from it.
const SCANOUT: usize = 0x800_0000;
const DDR3_BASE: u64 = 0x8000_0000;
// Borg's address 0 for the CPU, and the window's size.
const WINDOW: u64 = 0x9000_0000;
const WINDOW_BYTES: u64 = 0x1000_0000;
const DRM_FORMAT_XRGB8888: u32 = u32::from_le_bytes(*b"XR24");
// Borg's 4x4 tiles (borg_drm.h), linear, and the list's end (DRM_FORMAT_MOD_INVALID).
const MOD_TILED: u64 = 0x7f << 56 | 1;
const MODIFIERS: [u64; 3] = [MOD_TILED, 0, 0x00ff_ffff_ffff_ffff];

struct BorgDisplay;

impl kms::DisplayOps<BorgDrmDriver> for BorgDisplay {
    fn update(dev: &BorgDrmDevice, fb: Option<&kms::Framebuffer>) {
        // Base, pitch, width | height << 16, format (1: BGRA8 bytes, XRGB8888; 0: off; bit 2:
        // tiled, the pitch a row of tiles).
        let desc = match fb {
            Some(f) if f.format == DRM_FORMAT_XRGB8888 => {
                let (pitch, tiled) =
                    if f.modifier == MOD_TILED { (f.pitch * 4, 4) } else { (f.pitch, 0) };
                [(f.dma_addr - DDR3_BASE) as u32, pitch, f.width | f.height << 16, 1 | tiled]
            }
            _ => [0; 4],
        };
        let Some(mem) = dev.mem.try_access() else { return };
        for (i, w) in desc.iter().enumerate() {
            let _ = mem.try_write32(*w, SCANOUT + 4 * i);
        }
    }
}

// The command processor's registers (borg.rdl).
const CP_FENCE_ADDR: usize = 0x260;
const CP_BASE: usize = 0x270;
const CP_END: usize = 0x274;
const CP_TAIL: usize = 0x27c;
const IRQ_STATUS: usize = 0x280;
const IRQ_MASK: usize = 0x284;
const CP_BUSY: u32 = 1 << 31;

/// The ring: its object, kept alive while the command processor may read it.
struct Ring {
    obj: ARef<dma::Object<BoData>>,
    gpu: u32,
    size: u32,
    fence: usize,
}

impl Ring {
    fn fence(&self) -> u32 {
        // SAFETY: `fence` is a word inside the object, whose mapping lives as long as `obj`.
        unsafe { core::ptr::read_volatile(self.obj.vaddr().cast::<u8>().add(self.fence).cast()) }
    }
}

struct CpState {
    ring: Option<Ring>,
    /// IRQ_STATUS of an error, until the ring is set again.
    error: u32,
}

/// The command processor: the registers, and the waiters its interrupt wakes.
#[pin_data]
struct Cp {
    regs: Devres<IoMem<'static>>,
    #[pin]
    state: Mutex<CpState>,
    #[pin]
    fenced: CondVar,
}

impl irq::ThreadedHandler for Cp {
    fn handle_threaded(&self, _dev: &Device<Bound>) -> IrqReturn {
        let Some(regs) = self.regs.try_access() else { return IrqReturn::None };
        let st = regs.try_read32(IRQ_STATUS).unwrap_or(0);
        if st & 3 == 0 {
            return IrqReturn::None;
        }
        let _ = regs.try_write32(st & 3, IRQ_STATUS);
        drop(regs);
        let mut s = self.state.lock();
        if st & 2 != 0 {
            s.error = st;
        }
        self.fenced.notify_all();
        IrqReturn::Handled
    }
}

#[pin_data]
struct BoData {}

impl drm::gem::DriverObject for BoData {
    type Driver = BorgDrmDriver;
    type Args = ();

    fn new<Ctx: drm::DeviceContext>(
        _dev: &BorgDrmDevice<Ctx>,
        _size: usize,
        _args: (),
    ) -> impl PinInit<Self, Error> {
        try_pin_init!(Self {})
    }
}

#[pin_data]
struct BorgDrmFileData {}

impl drm::file::DriverFile for BorgDrmFileData {
    type Driver = BorgDrmDriver;

    fn open(_dev: &drm::Device<Self::Driver>) -> Result<Pin<KBox<Self>>> {
        KBox::try_pin_init(try_pin_init!(Self {}), GFP_KERNEL)
    }
}

type BorgDrmFile = drm::file::File<BorgDrmFileData>;

impl BorgDrmFileData {
    fn info(
        ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_info,
        _file: &BorgDrmFile,
    ) -> Result<u32> {
        args.reg_size = ddev.cp.handler().regs.try_access().ok_or(ENXIO)?.maxsize() as u32;
        args.mem_size = ddev.mem.try_access().ok_or(ENXIO)?.maxsize() as u32;
        args.abi = ABI;
        Ok(0)
    }

    fn reg_writes(
        ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_reg_writes,
        _file: &BorgDrmFile,
    ) -> Result<u32> {
        if args.count > MAX_WRITES {
            return Err(EINVAL);
        }
        let mut reader = UserSlice::new(
            UserPtr::from_addr(args.writes as usize),
            args.count as usize * 8,
        )
        .reader();
        for _ in 0..args.count {
            let offset = reader.read::<u32>()?;
            let value = reader.read::<u32>()?;
            if offset & 3 != 0 || !reg_map::contains(&reg_map::WRITABLE, offset) {
                return Err(EINVAL);
            }
            // The user copies fault, so they stay outside the Devres guard.
            ddev.cp.handler().regs.try_access().ok_or(ENXIO)?.try_write32(value, offset as usize)?;
        }
        Ok(0)
    }

    fn reg_read(
        ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_reg_read,
        _file: &BorgDrmFile,
    ) -> Result<u32> {
        if args.offset & 3 != 0 || !reg_map::contains(&reg_map::READABLE, args.offset) {
            return Err(EINVAL);
        }
        let regs = ddev.cp.handler().regs.try_access().ok_or(ENXIO)?;
        args.value = regs.try_read32(args.offset as usize)?;
        Ok(0)
    }

    fn mem_write(
        ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_mem,
        _file: &BorgDrmFile,
    ) -> Result<u32> {
        if args.offset & 3 != 0 || args.length & 3 != 0 {
            return Err(EINVAL);
        }
        let mut reader = UserSlice::new(
            UserPtr::from_addr(args.data as usize),
            args.length as usize,
        )
        .reader();
        let mut buf = [0u8; CHUNK];
        let mut done = 0;
        while done < args.length {
            let n = core::cmp::min(CHUNK as u32, args.length - done);
            reader.read_slice(&mut buf[..n as usize])?;
            let mem = ddev.mem.try_access().ok_or(ENXIO)?;
            for (i, w) in buf[..n as usize].chunks_exact(4).enumerate() {
                let word = u32::from_ne_bytes([w[0], w[1], w[2], w[3]]);
                mem.try_write32(word, (args.offset + done) as usize + i * 4)?;
            }
            done += n;
        }
        Ok(0)
    }

    fn gem_create(
        ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_gem_create,
        file: &BorgDrmFile,
    ) -> Result<u32> {
        if args.size == 0 || args.size > MAX_BO {
            return Err(EINVAL);
        }
        let size = (args.size as usize + 4095) & !4095;
        let obj = dma::Object::<BoData>::new(ddev, size)?;
        let gpu = obj.dma_addr().wrapping_sub(WINDOW);
        if gpu + size as u64 > WINDOW_BYTES {
            return Err(ENOMEM);
        }
        args.gpu = gpu as u32;
        args.handle = obj.create_handle(file)?;
        Ok(0)
    }

    fn gem_mmap(
        _ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_gem_mmap,
        file: &BorgDrmFile,
    ) -> Result<u32> {
        let obj = dma::Object::<BoData>::lookup_handle(file, args.handle)?;
        args.offset = obj.create_mmap_offset()?;
        Ok(0)
    }

    fn cp_ring(
        ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_cp_ring,
        file: &BorgDrmFile,
    ) -> Result<u32> {
        let obj = dma::Object::<BoData>::lookup_handle(file, args.handle)?;
        let (size, fence) = (args.size as usize, args.fence as usize);
        if size < 8 || size % 4 != 0 || fence % 4 != 0 || size.max(fence + 4) > obj.size() {
            return Err(EINVAL);
        }
        let gpu = obj.dma_addr().wrapping_sub(WINDOW);
        if gpu + obj.size() as u64 > WINDOW_BYTES {
            return Err(EINVAL);
        }
        let gpu = gpu as u32;
        let cp = ddev.cp.handler();
        let mut s = cp.state.lock();
        let regs = cp.regs.try_access().ok_or(ENXIO)?;
        if regs.try_read32(IRQ_STATUS)? & (CP_BUSY | 2) == CP_BUSY {
            return Err(EBUSY);
        }
        // Older bitstreams have no command processor: the fence register reads back as zero.
        regs.try_write32(gpu + fence as u32, CP_FENCE_ADDR)?;
        if regs.try_read32(CP_FENCE_ADDR)? != gpu + fence as u32 {
            return Err(ENODEV);
        }
        regs.try_write32(gpu + size as u32, CP_END)?;
        regs.try_write32(gpu, CP_BASE)?;
        regs.try_write32(3, IRQ_STATUS)?;
        regs.try_write32(3, IRQ_MASK)?;
        *s = CpState { ring: Some(Ring { obj, gpu, size: size as u32, fence }), error: 0 };
        Ok(0)
    }

    fn submit(
        ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_submit,
        _file: &BorgDrmFile,
    ) -> Result<u32> {
        let cp = ddev.cp.handler();
        let s = cp.state.lock();
        let r = s.ring.as_ref().ok_or(EINVAL)?;
        if args.tail % 4 != 0 || args.tail >= r.size {
            return Err(EINVAL);
        }
        cp.regs.try_access().ok_or(ENXIO)?.try_write32(r.gpu + args.tail, CP_TAIL)?;
        Ok(0)
    }

    fn wait(
        ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_wait,
        _file: &BorgDrmFile,
    ) -> Result<u32> {
        let cp = ddev.cp.handler();
        let mut s = cp.state.lock();
        let mut left = msecs_to_jiffies(args.timeout_ms);
        loop {
            let r = s.ring.as_ref().ok_or(EINVAL)?;
            if r.fence().wrapping_sub(args.seqno) as i32 >= 0 {
                args.status = 0;
                return Ok(0);
            }
            if s.error != 0 {
                args.status = s.error;
                return Ok(0);
            }
            if left == 0 {
                return Err(Error::from_errno(-(bindings::ETIME as i32)));
            }
            // The fence word is read again at least every 100 ms, should an interrupt be lost.
            let step = left.min(msecs_to_jiffies(100));
            left -= step;
            match cp.fenced.wait_interruptible_timeout(&mut s, step) {
                CondVarTimeoutResult::Signal { .. } => return Err(ERESTARTSYS),
                CondVarTimeoutResult::Woken { jiffies } => left += jiffies,
                CondVarTimeoutResult::Timeout => {}
            }
        }
    }

    fn mem_read(
        ddev: &BorgDrmDevice,
        args: &mut uapi::drm_borg_mem,
        _file: &BorgDrmFile,
    ) -> Result<u32> {
        if args.offset & 3 != 0 || args.length & 3 != 0 {
            return Err(EINVAL);
        }
        let mut writer = UserSlice::new(
            UserPtr::from_addr(args.data as usize),
            args.length as usize,
        )
        .writer();
        let mut buf = [0u8; CHUNK];
        let mut done = 0;
        while done < args.length {
            let n = core::cmp::min(CHUNK as u32, args.length - done);
            {
                let mem = ddev.mem.try_access().ok_or(ENXIO)?;
                for (i, w) in buf[..n as usize].chunks_exact_mut(4).enumerate() {
                    let word = mem.try_read32((args.offset + done) as usize + i * 4)?;
                    w.copy_from_slice(&word.to_ne_bytes());
                }
            }
            writer.write_slice(&buf[..n as usize])?;
            done += n;
        }
        Ok(0)
    }
}

kernel::of_device_table!(
    OF_TABLE,
    MODULE_OF_TABLE,
    <BorgPlatformDriver as platform::Driver>::IdInfo,
    [(of::DeviceId::new(c"gonsolo,borg"), ())]
);

impl platform::Driver for BorgPlatformDriver {
    type IdInfo = ();
    type Data<'bound> = BorgPlatformDriverData;
    const OF_ID_TABLE: Option<of::IdTable<Self::IdInfo>> = Some(&OF_TABLE);

    fn probe<'bound>(
        pdev: &'bound platform::Device<Core<'_>>,
        _info: Option<&'bound Self::IdInfo>,
    ) -> impl PinInit<Self::Data<'bound>, Error> + 'bound {
        let regs = pdev.io_request_by_index(0).ok_or(ENODEV)?.iomap()?.into_devres()?;
        let mem = pdev.io_request_by_index(1).ok_or(ENODEV)?.iomap()?.into_devres()?;
        dma::use_reserved_memory(pdev.as_ref())?;

        let cp = try_pin_init!(Cp {
            regs,
            state <- new_mutex!(CpState { ring: None, error: 0 }),
            fenced <- new_condvar!(),
        });
        let data = try_pin_init!(BorgDeviceData {
            cp <- pdev.request_threaded_irq_by_index(irq::Flags::ONESHOT, 0, c"borg", cp),
            mem,
            display <- kms::SimpleDisplay::new(640, 480),
        });
        let bdev = drm::UnregisteredDevice::<BorgDrmDriver>::new(pdev.as_ref(), data)?;
        bdev.display.init(&bdev, &[DRM_FORMAT_XRGB8888], &MODIFIERS)?;
        let bdev = drm::driver::Registration::new_foreign_owned(bdev, pdev.as_ref(), 0)?;
        kms::SimpleDisplay::<BorgDrmDriver, BorgDisplay>::setup_console(bdev);

        dev_info!(pdev, "Borg GPU registered\n");
        Ok(BorgPlatformDriverData {
            _device: bdev.into(),
        })
    }
}

#[pinned_drop]
impl PinnedDrop for BorgPlatformDriverData {
    fn drop(self: Pin<&mut Self>) {}
}

const INFO: drm::DriverInfo = drm::DriverInfo {
    major: 1,
    minor: 0,
    patchlevel: 0,
    name: c"borg",
    desc: c"Borg GPU",
};

#[vtable]
impl drm::Driver for BorgDrmDriver {
    type Data = BorgDeviceData;
    type File = BorgDrmFileData;
    type Object<R: drm::DeviceContext> = dma::Object<BoData, R>;

    const INFO: drm::DriverInfo = INFO;
    const FEAT_RENDER: bool = true;
    const FEAT_MODESET: bool = true;
    const FBDEV_PROBE: Option<
        unsafe extern "C" fn(
            *mut bindings::drm_fb_helper,
            *mut bindings::drm_fb_helper_surface_size
        ) -> core::ffi::c_int,
    > = Some(bindings::drm_fbdev_dma_driver_fbdev_probe);

    kernel::declare_drm_ioctls! {
        (BORG_INFO, drm_borg_info, ioctl::RENDER_ALLOW, BorgDrmFileData::info),
        (BORG_REG_WRITES, drm_borg_reg_writes, ioctl::RENDER_ALLOW, BorgDrmFileData::reg_writes),
        (BORG_REG_READ, drm_borg_reg_read, ioctl::RENDER_ALLOW, BorgDrmFileData::reg_read),
        (BORG_MEM_WRITE, drm_borg_mem, ioctl::RENDER_ALLOW, BorgDrmFileData::mem_write),
        (BORG_MEM_READ, drm_borg_mem, ioctl::RENDER_ALLOW, BorgDrmFileData::mem_read),
        (BORG_GEM_CREATE, drm_borg_gem_create, ioctl::RENDER_ALLOW, BorgDrmFileData::gem_create),
        (BORG_GEM_MMAP, drm_borg_gem_mmap, ioctl::RENDER_ALLOW, BorgDrmFileData::gem_mmap),
        (BORG_CP_RING, drm_borg_cp_ring, ioctl::RENDER_ALLOW, BorgDrmFileData::cp_ring),
        (BORG_SUBMIT, drm_borg_submit, ioctl::RENDER_ALLOW, BorgDrmFileData::submit),
        (BORG_WAIT, drm_borg_wait, ioctl::RENDER_ALLOW, BorgDrmFileData::wait),
    }
}

kernel::module_platform_driver! {
    type: BorgPlatformDriver,
    name: "borg",
    authors: ["Andreas Wendleder"],
    description: "Borg GPU and its display",
    license: "Dual MIT/GPL",
}
