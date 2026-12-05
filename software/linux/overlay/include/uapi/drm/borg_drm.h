/* SPDX-License-Identifier: GPL-2.0 WITH Linux-syscall-note */
/* Borg GPU render node: the command processor's ring and fences, buffer objects, and for
 * bring-up register writes and word access to the GPU memory carve-out. */
#ifndef _UAPI_BORG_DRM_H_
#define _UAPI_BORG_DRM_H_

#include "drm.h"

#if defined(__cplusplus)
extern "C" {
#endif

#define DRM_BORG_INFO        0x00
#define DRM_BORG_REG_WRITES  0x01
#define DRM_BORG_REG_READ    0x02
#define DRM_BORG_MEM_WRITE   0x03
#define DRM_BORG_MEM_READ    0x04
#define DRM_BORG_GEM_CREATE  0x05
#define DRM_BORG_GEM_MMAP    0x06
#define DRM_BORG_CP_RING     0x07
#define DRM_BORG_SUBMIT      0x08
#define DRM_BORG_WAIT        0x09

/* Sizes in bytes of the register block and of the GPU memory. */
struct drm_borg_info {
	__u32 reg_size;
	__u32 mem_size;
	__u32 abi;
	__u32 pad;
};

/* `writes` points to `count` pairs of __u32 {offset, value}. */
struct drm_borg_reg_writes {
	__u64 writes;
	__u32 count;
	__u32 pad;
};

struct drm_borg_reg_read {
	__u32 offset;
	__u32 value;
};

/* Copy `length` bytes (multiple of 4) between `data` and GPU memory at `offset`. */
struct drm_borg_mem {
	__u64 data;
	__u32 offset;
	__u32 length;
};

/* A buffer object in Borg's memory, at GPU address `gpu`: `size` is rounded up to pages; the
 * handle is closed with DRM_IOCTL_GEM_CLOSE. */
struct drm_borg_gem_create {
	__u64 size;
	__u32 handle;
	__u32 gpu;
};

/* The offset to pass to mmap() on the render node to map the object. */
struct drm_borg_gem_mmap {
	__u32 handle;
	__u32 pad;
	__u64 offset;
};

/* The command processor's ring: the first `size` bytes of buffer object `handle`, and its fence
 * word (CP_FENCE_ADDR) at byte `fence` of the same object. Needs the command processor idle or
 * stopped on an error, which this clears; the fence and error interrupts are enabled. */
struct drm_borg_cp_ring {
	__u32 handle;
	__u32 size;
	__u32 fence;
	__u32 pad;
};

/* Runs the ring up to byte `tail` of it (CP_TAIL). */
struct drm_borg_submit {
	__u32 tail;
	__u32 pad;
};

/* Sleeps until the fence word reaches `seqno` (a wrapping compare) or the command processor stops
 * on an error, for at most `timeout_ms` (-ETIME after). `status`: 0, or IRQ_STATUS of the error. */
struct drm_borg_wait {
	__u32 seqno;
	__u32 timeout_ms;
	__u32 status;
	__u32 pad;
};

/*
 * Borg's 4x4 tiles (a tile's 16 pixels in a row of memory, tile after tile; a row of tiles after
 * the other), as Borg renders and the scan-out reads them. A framebuffer's pitch is a pixel row's
 * worth: a row of tiles is four times it. Provisional vendor: not registered in drm_fourcc.h.
 */
#define DRM_FORMAT_MOD_BORG_TILED_4X4 ((0x7fULL << 56) | 1)

/* An enum, not #defines: bindgen turns enum constants into Rust constants. */
enum {
	DRM_IOCTL_BORG_INFO       = DRM_IOR(DRM_COMMAND_BASE + DRM_BORG_INFO, struct drm_borg_info),
	DRM_IOCTL_BORG_REG_WRITES = DRM_IOW(DRM_COMMAND_BASE + DRM_BORG_REG_WRITES,
					    struct drm_borg_reg_writes),
	DRM_IOCTL_BORG_REG_READ   = DRM_IOWR(DRM_COMMAND_BASE + DRM_BORG_REG_READ,
					     struct drm_borg_reg_read),
	DRM_IOCTL_BORG_MEM_WRITE  = DRM_IOW(DRM_COMMAND_BASE + DRM_BORG_MEM_WRITE,
					    struct drm_borg_mem),
	DRM_IOCTL_BORG_MEM_READ   = DRM_IOW(DRM_COMMAND_BASE + DRM_BORG_MEM_READ,
					    struct drm_borg_mem),
	DRM_IOCTL_BORG_GEM_CREATE = DRM_IOWR(DRM_COMMAND_BASE + DRM_BORG_GEM_CREATE,
					     struct drm_borg_gem_create),
	DRM_IOCTL_BORG_GEM_MMAP   = DRM_IOWR(DRM_COMMAND_BASE + DRM_BORG_GEM_MMAP,
					     struct drm_borg_gem_mmap),
	DRM_IOCTL_BORG_CP_RING    = DRM_IOW(DRM_COMMAND_BASE + DRM_BORG_CP_RING,
					    struct drm_borg_cp_ring),
	DRM_IOCTL_BORG_SUBMIT     = DRM_IOW(DRM_COMMAND_BASE + DRM_BORG_SUBMIT,
					    struct drm_borg_submit),
	DRM_IOCTL_BORG_WAIT       = DRM_IOWR(DRM_COMMAND_BASE + DRM_BORG_WAIT,
					     struct drm_borg_wait),
};

#if defined(__cplusplus)
}
#endif

#endif /* _UAPI_BORG_DRM_H_ */
