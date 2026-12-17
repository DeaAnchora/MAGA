// Position-independent leaf templates. No calls, no Dart stack allocation.
.text
.macro begin name, bit
.balign 8
.global \name
.hidden \name
\name:
    sub sp, sp, #144
    str q29,[sp,#128]
    stp x8,x9,[sp]
    stp x10,x11,[sp,#16]
    stp x12,x13,[sp,#32]
    stp x14,x16,[sp,#48]
    mrs x8,nzcv
    mrs x9,fpsr
    stp x8,x9,[sp,#64]
    str q31,[sp,#80]
    str x17,[sp,#96]
    str q30,[sp,#112]
    ldr x8, 99f
    ldar w9,[x8]
    tbz w9,#\bit,90f
.endm
.macro restore
    ldr q30,[sp,#112]
    ldr x17,[sp,#96]
    ldr q31,[sp,#80]
    ldp x8,x9,[sp,#64]
    msr nzcv,x8
    msr fpsr,x9
    ldp x14,x16,[sp,#48]
    ldp x12,x13,[sp,#32]
    ldp x10,x11,[sp,#16]
    ldp x8,x9,[sp]
    ldr q29,[sp,#128]
    add sp,sp,#144
.endm
.macro finish name
    b 98f
    .balign 8
    .global \name\()_end
    .hidden \name\()_end
\name\()_end:
98: nop
    nop
99: .quad 0
.endm
.macro count offset
    add x16,x8,#\offset
81: ldxr w14,[x16]
    add w14,w14,#1
    stxr w17,w14,[x16]
    cbnz w17,81b
.endm
// All offsets refer to tagged pointers. Reject null/late sentinel before dereference.
.macro object low,fail
    tbz \low,#0,\fail
    cmp \low,w22
    b.eq \fail
    ldr x16,[x27,#0x40]
    cmp \low,w16
    b.eq \fail
.endm
.macro expand reg,low,fail=90f
    object \low,\fail
    add \reg,\reg,x28,lsl #32
.endm
.macro model ctrl
    ldur w10,[\ctrl,#0x83]
    expand x10,w10
.endm
.macro desktop
    ldur x11,[x10,#0x47]
    cmn x11,#100
    b.ne 90f
    ldur x11,[x10,#15]
.endm
.macro folder
    desktop
    cmp x11,#2
    b.eq 82f
    sub x12,x11,#21
    cmp x12,#1
    b.ls 82f
    sub x12,x11,#51
    cmp x12,#5
    b.hi 90f
82:
.endm
.macro single
    ldur x12,[x10,#31]
    cmp x12,#1
    b.ne 90f
    ldur x12,[x10,#39]
    cmp x12,#1
    b.ne 90f
.endm
// ShortcutIconWidget uses the same model slot as the _a size getters.
.macro shortcut ctrl,field=0x157
    mov x11,#\field
    ldr w10,[\ctrl,x11]
    expand x10,w10
    desktop
    cbnz x11,90f
    single
.endm
// Read the initialized currentConfig cache: a full-width static slot, then
// compressed controller+0x2f (Rx) and Rx+0x13 (value). Do not call GetX here.
.macro grid dst,fail
    ldr x16,[x26,#0x78]
    ldr \dst,[x16,#0x2be0]
    object w12,\fail
    ldur w12,[\dst,#0x2f]
    expand x12,w12,\fail
    ldur w12,[x12,#0x13]
    expand x12,w12,\fail
.endm
// Minimum room for the measured 12.8 dp glyphs, including descent and shadow.
.macro title_floor reg,tmp
    fmov \tmp,#16.0
    fmax \reg,\reg,\tmp
.endm
// Positive IEEE-754 doubles: unsigned bit order rejects NaN, infinity and negatives.
.macro dimension dst,offset
    ldur x12,[x0,#\offset]
    dimension_bits \dst,x12
.endm
.macro dimension_bits dst,src,fail=90f
    mov x13,#0x4038000000000000 // 24
    cmp \src,x13
    b.lo \fail
    mov x13,#0x4070000000000000 // 256
    cmp \src,x13
    b.hi \fail
    fmov d31,\src
    fcvtzu \dst,d31,#16
.endm
.macro sample name,offset
    begin \name,0
    model x1
    desktop
    sub x11,x11,#21
    cmp x11,#1
    b.hi 90f
    single
    dimension w9,15
    dimension w10,23
    orr x9,x9,x10,lsl #32
    add x12,x8,#16
    stlr x9,[x12]
    count 4
90: restore
    ldur d0,[x0,#\offset]
    finish \name
.endm
sample cover_w,15
sample cover_h,23

// Pad 1x1 big-folder spec, not the small FolderLayout1x1 icon.
// 99c034 returns 1 - base*scale. 99b874/99b8e0 multiply the cell axes
// by (span - percent); 17fd734 removes the extra half top inset.
// x12 = GridConfig. Use the same pool doubles and device tests as Dart.
.macro initial_cover fail
    ldr x16,[x26,#0x78]
    ldr x10,[x16,#0x2bd8]
    object w10,\fail
    ldur w11,[x10,#0x57]
    tbz w11,#4,71f
    ldur x11,[x10,#0x37]
    cmp x11,#2
    b.eq 71f
    fmov d30,#1.0
    cbnz x11,72f
    add x16,x27,#0x22,lsl #12
    ldr d30,[x16,#0x638]
    b 72f
71: add x16,x27,#0x1a,lsl #12
    ldr d30,[x16,#0xbb0]
72: ldur d31,[x10,#0x3f]
    fmov d29,#8.0
    fcmp d29,d31
    b.le 73f
    add x16,x27,#9,lsl #12
    ldr d31,[x16,#0xea8]
    b 74f
73: add x16,x27,#0x1e,lsl #12
    ldr d31,[x16,#0xa60]
74: fmul d30,d30,d31
    ldur d31,[x12,#0x2b]
    fmul d31,d31,d30
    fmov x11,d31
    dimension_bits w9,x11,\fail
    ldur d31,[x12,#0x33]
    fmul d31,d31,d30
    fmov x11,d31
    dimension_bits w10,x11,\fail
    orr x9,x9,x10,lsl #32
    // A concurrently published measured pair always wins.
    add x13,x8,#16
75: ldaxr x10,[x13]
    cbnz x10,76f
    stlxr w11,x9,[x13]
    cbnz w11,75b
    count 4
    b 77f
76: clrex
    mov x9,x10
77:
.endm

begin cover_early,0
    add x13,x8,#16
    ldar x9,[x13]
    cbnz x9,90f
    mov x12,x0
    initial_cover 90f
90: restore
    ldur w1,[x0,#0x6b]
    finish cover_early

// Mode 1: keep the stock gap and cap both axes proportionally only if the
// current row is too short. This is recalculated with portrait/landscape GridConfig.
.macro title_budget height
    ldur w10,[x12,#0x6f]
    expand x10,w10
    ldur d30,[x10,#0x27] // titleHeight per line
    title_floor d30,d31
    ldur w11,[x12,#0x6b]
    expand x11,w11
    ldur x11,[x11,#7] // GridController.titleLines, unboxed
    cmp x11,#1
    csinc x11,x11,xzr,ge
    scvtf d31,x11
    fmul d30,d30,d31
    ldur x11,[x10,#0xf] // titleMarginTop (integer dp)
    scvtf d31,x11
    fadd d30,d30,d31
    // Use the same row stride as the workspace and folder layout.
    ldur d31,[x12,#0x33]
    fsub d30,d31,d30
    fcmp d30,#0.0
    b.le 90f
    lsr x10,x9,#32
    ucvtf d31,w10,#16
    fcmp d30,d31
    b.ge 87f
.if \height
    fmov d31,d30
.else
    fdiv d30,d30,d31
    ucvtf d31,w9,#16
    fmul d31,d31,d30
.endif
    b 88f
87:
    cover_axis \height
88:
.endm
.macro cover_axis height
.if \height
    lsr x10,x9,#32
    ucvtf d31,w10,#16
.else
    ucvtf d31,w9,#16
.endif
.endm
// Desktop getter results feed onInit's second boxing operation. Patch the
// value before the first box, and cover later independent cache writers.
.macro icon name,field,height,value,frame=-8,offset=7
    begin \name,0
    ldur x9,[x29,#\frame]
    shortcut x9,\field
    add x13,x8,#16
    ldar x9,[x13]
    ldar w10,[x8]
    tbz w10,#2,85f
    cbnz x9,87f // Hide-title with a sample does not need the GridController
85: grid x12,87f
    cbnz x9,86f
    initial_cover 90f
86: ldar w10,[x8]
    tbnz w10,#2,87f
    title_budget \height
    b 83f
87: cbz x9,90f // late GridController: keep a known cover, otherwise use stock
    cover_axis \height
83: fmov \value,d31
    count 8
90: restore
    stur \value,[x0,#\offset]
    finish \name
.endm
icon height_a,0x157,1,d1
icon height_b,0x13f,1,d1
icon width_a,0x157,0,d1
icon width_b,0x13f,0,d1
icon vsync_ha,0x157,1,d0,-16
icon vsync_wa,0x157,0,d1,-16
icon vsync_hb,0x13f,1,d1,-16
icon vsync_wb,0x13f,0,d0,-16
icon drawable_h,0x157,1,d0
icon drawable_w,0x157,0,d0
// Fresh Size in getIconImage, including caches populated before activation.
icon image_w,0x157,0,d0,-24
icon image_h,0x157,1,d0,-24,15

// _buildTextWidget: x0 is the controller, not the widget. Keep the stock
// visibility checks on every path except the scoped, explicit hide mode.
begin title_hide,2
    tbz w9,#0,90f
    shortcut x0
    restore
    b 98f+4
90: restore
    ldur w1,[x0,#0xfb]
    finish title_hide

// Pad _buildLayout: [Spacer, icon, Expanded(title)] splits the space
// left after the icon equally, even when _getTopPadding returns zero.
// Replace only the leading child in the fresh array with the same empty
// widget used by Spacer.build and _buildTextWidget. The title keeps its
// native margin, alignment and flex, now with the entire remainder.
begin title_spacer,0
    tbnz w9,#2,90f
    ldur x9,[x29,#-0x10] // ShortcutIconGetxController, saved at 16cfe90
    shortcut x9
    ldur w11,[x9,#0xfb] // stock hide-title flag, as at 16d0970
    add x12,x22,#0x30
    cmp w11,w12
    b.ne 90f
    ldr x11,[x27,#0x63e0]
    stur w11,[x0,#0xf]
    restore
    b 98f
90: restore
    stur w16,[x0,#0xf]
    finish title_spacer

// _getTopPadding: after its hotseat test, the controller is [x29-8].
// Mode 2 retains the stock alignment, including this padding decision.
begin title_padding,0
    tbnz w9,#2,90f
    ldur x9,[x29,#-8]
    shortcut x9
    restore
    // Reuse the exact no-padding epilogue above the patch point.
    b 98f+4
90: restore
    ldur x0,[x29,#-8]
    finish title_padding

// _buildTextWidget: enlarge the existing title SizedBox's freshly boxed
// double. Its slow allocation path rejoins here with the same frame layout.
begin title_height,0
    tbnz w9,#2,90f
    ldur x9,[x29,#-24]
    shortcut x9
    ldur x11,[x29,#-0x30] // raw titleLines used by the stock height formula
    cmp x11,#1
    b.lt 90f
    scvtf d30,x11
    fmov d31,#16.0
    fmul d31,d31,d30
    fmax d0,d0,d31
90: restore
    stur d0,[x0,#7]
    finish title_height

// Only the folder arm of WidgetFactory. Keep the subsequent preview-mode guard.
begin handle,1
    ldur x10,[x29,#-24]
    folder
    count 32
    add x0,x22,#0x20
90: restore
    tbz w0,#4,91f
    b 98f
91: b 98f+4
    finish handle

// Read actual card geometry from the owning controller. These are the
// same raw width/height fields read by _onDragDown at 0x1d455b8.
.macro card_bounds ctrl
    model \ctrl
    folder
    mov x11,#0x19f
    ldr w12,[\ctrl,x11]
    expand x12,w12
    ldur x13,[x12,#0xf]
    ldur x14,[x12,#0x17]
    mov x11,#0x3ff0000000000000 // 1.0
    cmp x13,x11
    ccmp x14,x11,#0,hs
    b.lo 90f
    mov x11,#0x4090000000000000 // 1024.0; also rejects nonfinite values
    cmp x13,x11
    b.hi 90f
    cmp x14,x11
    b.hi 90f
.endm
.macro set_bounds wrapper
    stur x13,[\wrapper,#0x4b]
    stur x14,[\wrapper,#0x53]
    stur x13,[\wrapper,#0x77]
    stur x14,[\wrapper,#0x7f]
    stur x13,[\wrapper,#0xab]
    stur x14,[\wrapper,#0xb3]
.endm

begin handle_init,1
    ldur x9,[x29,#-0x68]
    card_bounds x9
    set_bounds x3
    restore
    ldur d0,[x3,#0xb3]
    b 98f+4
90: restore
    ldur d0,[x2,#0x2b]
    finish handle_init

// didUpdateWidget and idle visibility sync obtain the actual folder
// controller here, before updating the cached SpanSize from its model.
begin handle_sync,1
    card_bounds x0
    ldur x9,[x29,#-0x48]
    set_bounds x9
90: restore
    ldur w1,[x0,#0x83]
    finish handle_sync

// The idle horizontal branch otherwise reloads a type preset instead of
// using the real card size written by initState and _syncSpanFromInfo.
// didUpdateWidget 15afd1c: State.info + 7 is the ItemInfoModel.
.macro folder_wrapper wrapper
    ldur w10,[\wrapper,#0x17]
    expand x10,w10
    ldur w10,[x10,#7]
    expand x10,w10
    folder
.endm
begin handle_left,1
    ldur x9,[x29,#-0x10]
    folder_wrapper x9
    // Width from the controller, not the possibly stale helper cache.
    ldur x13,[x9,#0x4b]
    mov x14,#0x4038000000000000
    cmp x13,x14
    b.lo 90f
    mov x14,#0x4090000000000000
    cmp x13,x14
    b.hi 90f
    count 48
    fmov d0,x13
    restore
    b 98f+4
90: restore
    ldur d0,[x0,#0xf]
    finish handle_left

begin handle_top,1
    folder_wrapper x0
    // The stock anchor is spanY * stride - preset bottom inset. A card
    // centered in that row moves its bottom by half the height difference.
    ldur x13,[x0,#0x53]
    mov x14,#0x4038000000000000
    cmp x13,x14
    b.lo 90f
    mov x14,#0x4090000000000000
    cmp x13,x14
    b.hi 90f
    fmov d30,x13
    ldur d31,[x1,#0x17]
    fsub d30,d30,d31
    fmov d31,#0.5
    fmul d0,d30,d31
    count 48
    restore
    b 98f+4
90: restore
    eor v0.16b,v0.16b,v0.16b
    finish handle_top

// _supportCornerDrag epilogue: identify the caller before following its frame.
.macro match reg,va,label
    movz x16,#(\va & 0xffff)
    movk x16,#(\va >> 16),lsl #16
    cmp \reg,x16
    b.eq \label
.endm
begin controller,1
    ldp x9,x12,[x29]
    ldr x13,[x8,#24]
    sub x12,x12,x13
    match x12,0xb5e288,1f
    match x12,0x1ceee08,1f
    match x12,0x1cef8c4,1f
    match x12,0x1a0e448,2f
    match x12,0x1a79bac,2f
    b 90f
1:  ldur x9,[x9,#-16]
    b 3f
2:  ldur x9,[x9,#-8]
3:  model x9
    folder
    count 36
    add x0,x22,#0x20
90: restore
    mov x15,x29
    finish controller

// Supported desktop sizes; x13/x14 hold unboxed X/Y, x12 is scratch.
.macro valid_span fail=90f
    sub x12,x13,#1
    cmp x12,#3
    b.hi \fail
    sub x12,x14,#1
    cmp x12,#1
    b.hi \fail
    cmp x13,#3
    b.eq \fail
    cmp x13,#4
    b.ne 80f
    cmp x14,#2
    b.ne \fail
80:
.endm

// doCornerDragEnd frame -> context -> event -> SpanSize.
.macro target_span frame=x29,fail=90f
    ldur x9,[\frame,#-24]
    ldur w9,[x9,#19]
    expand x9,w9,\fail
    ldur w12,[x9,#19]
    expand x12,w12,\fail
    ldur x13,[x12,#7]
    ldur x14,[x12,#15]
    valid_span \fail
.endm

// A live transition can already have installed the target type (but
// measured it with Pad defaults). Bypass only the drag-end equality exit.
begin drag_rebuild,1
    ldr x13,[x8,#24]
    ldp x9,x12,[x29]
    sub x12,x12,x13
    match x12,0x1a0ec04,1f
    match x12,0x1a0ec38,1f
    b 90f
1:  mov x10,x0
    folder
    target_span x9
    restore
    b 98f
90: restore
    b.eq 98f+4
    finish drag_rebuild

// Validate every frame before following it. x13 holds image bias until
// the owning frame has been identified. No heap pointers survive the hook.
.macro parent
    ldp x9,x12,[x9]
    sub x12,x12,x13
.endm
.macro measure name,forced
    begin \name,1
    mov x9,x29
    ldr x13,[x8,#24]
.if \forced == 2
    // FolderLayoutStrategy.calItemSize from BigFolderCommonStrategy.
    parent
    match x12,0x17fd8dc,21f
    b 90f
21:
.endif
    parent
    match x12,0x9877e4,1f
    match x12,0x987800,1f
    b 90f
1:  parent
    match x12,0xa684f4,2f
    match x12,0xb65478,7f
    match x12,0x987794,3f
    b 90f
2:  ldur x9,[x9,#-8]
    b 6f
3:  parent
    match x12,0x9876e4,4f
    b 90f
4:  parent
    // All eight big constructors are direct BLs in the guarded factory.
    mov x14,x12
    movz x16,#0x750c
    movk x16,#0x98,lsl #16
    sub x12,x12,x16
    cmp x12,#0x178
    b.hi 90f
    parent
    match x12,0x1cee968,7f
    match x12,0xa6ab70,10f
    match x12,0x1a0e8cc,11f
    match x12,0xb5e8c0,14f
    // _currentAnchorOffset and FolderHelper._initLayoutStrategyCache
    // have no owning model. Use their exact preset constructor instead.
    movz x17,#0xe0d8
    movk x17,#0x162,lsl #16
    sub x16,x12,x17
    cmp x16,#0xfc
    b.ls 14f
    movz x17,#0x7290
    movk x17,#0x98,lsl #16
    sub x16,x12,x17
    cmp x16,#0x118
    b.ls 14f
    b 90f
7:  ldur x9,[x9,#-16]
    b 6f
10: parent
    match x12,0x1a0ec04,11f
    match x12,0x1a0ec38,11f
    match x12,0xb5ec8c,14f
    b 90f
11: ldur x14,[x9,#-8]
    model x14
    folder
    target_span x9
    b 13f
6:  model x9
    folder
    ldur x13,[x10,#31]
    ldur x14,[x10,#39]
    valid_span
    b 13f
14: // LR is in [98750c,987684]; partition by constructor, not item count.
    and x14,x14,#0xfff
    mov x13,#2
    cmp x14,#0x538
    b.ls 15f // 21,22
    cmp x14,#0x574
    b.ne 16f
    mov x13,#1 // 51
    b 15f
16: cmp x14,#0x5a0
    b.eq 17f // 52
    cmp x14,#0x608
    b.hi 17f // 55,56
    mov x13,#4 // 53,54
15: mov x14,#2
    b 13f
17: mov x14,#1
13:
.if \forced == 2
    // At 17fdac0, Y is live in x1 but X is reloaded at 17fdb0c.
    stur x13,[x29,#-0x18]
    mov x0,x13
    mov x1,x14
.else
    lsl x1,x13,#1
    lsl x2,x14,#1
    count 40
    b 91f
90:
.if \forced
    mov x2,#2
.else
    mov x2,x0
.endif
91:
.endif
.if \forced == 2
90: ldur x2,[x29,#-8]
.endif
    restore
    finish \name
.endm
measure spec_fixed,1
measure spec_dynamic,0
measure outer_span,2

// Choose a native strategy for the same pair used by measure and commit.
begin mapped_type,1
    ldur x9,[x29,#-8]
    model x9
    folder
    target_span x29,89f
    cmp x13,#1
    b.ne 1f
    cmp x14,#1
    mov x0,#2
    mov x12,#51
    csel x0,x0,x12,eq
    b 90f
1:  cmp x13,#4
    b.eq 4f
    cmp x14,#1
    b.eq 2f
    cmp x0,#22
    mov x12,#21
    csel x0,x0,x12,eq
    // A legacy 1x1 model can already have a 2x2 type. Use its sibling
    // for an actual resize, so stock changeFolderType doesn't early-out.
    cmp x0,x11
    b.ne 90f
    ldur x12,[x10,#31]
    ldur x14,[x10,#39]
    cmp x12,#2
    ccmp x14,#2,#0,eq
    b.eq 90f
    mov x12,#43
    sub x0,x12,x0
    b 90f
2:  mov x0,#52
    sub x12,x11,#55
    cmp x12,#1
    b.hi 90f
    ldur x12,[x10,#31]
    ldur x14,[x10,#39]
    cmp x12,#2
    ccmp x14,#1,#0,eq
    csel x0,x11,x0,eq
    b 90f
4:  cmp x0,#54
    mov x12,#53
    csel x0,x0,x12,eq
    b 90f
89: count 44
90: restore
    mov x2,x0
    finish mapped_type

// Single publication just before RTL compensation, clamping and persistence.
// Only accept pairs consistent with the type selected by the stock controller.
begin commit,1
    mov x10,x0
    folder
    target_span
    cmp x11,#52
    b.eq 2f
    cmp x11,#51
    b.eq 3f
    cmp x11,#53
    b.lo 1f
    cmp x11,#54
    b.ls 4f
    b 2f // 55/56 are Pad 2x1 presets
1:  cmp x11,#2
    b.ne 7f
    cmp x13,#1
    ccmp x14,#1,#0,eq
    b.eq 6f
    b 8f
7:  cmp x13,#2
    ccmp x14,#2,#0,eq
    b.eq 6f
    b 8f
2:  cmp x13,#2
    b.ne 8f
    cmp x14,#1
    b.eq 6f
    b 8f
3:  cmp x13,#1
    b.ne 8f
    b 5f
4:  cmp x13,#4
    b.ne 8f
5:  cmp x14,#2
    b.ne 8f
6:  stur x13,[x0,#31]
    stur x14,[x0,#39]
    count 12
    restore
    b 98f
8:  count 44
90: restore
    stur x1,[x0,#39]
    finish commit

// Q16.16 dp, including a defensive range check across concurrent config updates.
.macro radius reg
    ldr w12,[x8,#52]
    cbz w12,90f
    mov w13,#0x80000
    cmp w12,w13
    csel w12,w13,w12,lo
    mov w13,#0x300000
    cmp w12,w13
    csel w12,w13,w12,hi
    ucvtf \reg,w12,#16
.endm
.macro ratio reg
    radius \reg
    mov w13,#100
    ucvtf d30,w13
    tbz w9,#0,1f
    ldr w12,[x8,#16]
    cbz w12,1f
    ucvtf d30,w12,#16
1:  fdiv \reg,\reg,d30
    mov w12,#48
    mov w13,#100
    ucvtf d29,w12
    ucvtf d30,w13
    fdiv d29,d29,d30
    fmin \reg,\reg,d29
.endm

// Only styles 2 and 3 use the folder frame.
.macro frame_style
    tbz w9,#4,90f
    ldr w12,[x8,#116]
    sub w12,w12,#1
    cmp w12,#2
    b.hi 90f
.endm
.macro foreground_light
    ldr w12,[x8,#116]
    tbz w12,#0,90f // 1 or 3
.endm
begin folder_radius,3
    ldr x10,[x29,#8]
    ldr x11,[x8,#24]
    sub x10,x10,x11
    adr x11,2f
    mov w12,#16
    lsr x13,x10,#32
    cbnz x13,90f
1:  ldr w13,[x11],#4
    cmp w10,w13
    b.eq 3f
    subs w12,w12,#1
    b.ne 1b
    frame_style
    mov w13,#0x1568
    movk w13,#0x171,lsl #16
    cmp w10,w13
    b.eq 3f
    mov w13,#0x830c
    movk w13,#0x19e,lsl #16
    cmp w10,w13
    b.ne 90f
    b 3f
2:  .word 0xa68ae4, 0xa69d4c, 0xa69ddc, 0xa6ae64, 0xb61448, 0x106f5d0, 0x1a79e50, 0x1cee9b0, 0x16f01bc, 0x16f05c4, 0x16f05d0, 0xb5da60, 0x13a8a80, 0x1bffcd8, 0x1d450dc, 0x1d7f98c
3:  ldr w10,[x8,#72]
    cbnz w10,4f
    fcvtzu w10,d0,#16
    str w10,[x8,#72]
4:  radius d0
    count 56
90: restore
    mov x15,x29
    finish folder_radius

// Preserve the stock isDefaultTheme branch and custom mask path.
begin icon_radius,3
    ratio d31
    fmul d1,d2,d31
    count 60
    restore
    b 98f
90: restore
    fdiv d1,d3,d0
    finish icon_radius

// Painter frame: Size at FP-32; c54b1c/c54b38 use tagged +7/+15.
// Size is a proxy, not a container id. Reject missing or small samples.
.macro match_paint frame
    tbz w9,#0,90f
    ldr x11,[x8,#16]
    lsr x12,x11,#32
    mov w13,#0x480000 // 72 dp
    cmp w11,w13
    b.lo 90f
    cmp w12,w13
    b.lo 90f
    ldur x10,[\frame,#-32]
    fmov d29,#4.0
    ucvtf d30,w11,#16
    ldur d31,[x10,#7]
    fabd d31,d31,d30
    fcmp d31,d29
    b.hi 90f
    ucvtf d30,w12,#16
    ldur d31,[x10,#15]
    fabd d31,d31,d30
    fcmp d31,d29
    b.hi 90f
.endm
.macro paint_parent lo
    ldp x14,x10,[x29]
    ldr x11,[x8,#24]
    sub x10,x10,x11
    mov x11,#\lo
    movk x11,#0xc5,lsl #16
    cmp x10,x11
    b.ne 90f
    match_paint x14
.endm

// Dart true (bit 4 clear) selects plain Paint; extended is the taken branch.
.macro paint_dimension field,last,peak
    ldur d31,[x10,#\field]
    fcvtzu w11,d31,#16
    str w11,[x8,#\last]
    add x16,x8,#\peak
71: ldxr w12,[x16]
    cmp w11,w12
    b.ls 72f
    stxr w14,w11,[x16]
    cbnz w14,71b
    b 73f
72: clrex
73:
.endm
begin glass_path,4
    foreground_light
    ldur x10,[x29,#-32]
    object w10,90f
    count 80
    paint_dimension 7,84,92
    paint_dimension 15,88,96
    ubfx w10,w4,#4,#1
    eor w10,w10,#1
    ldur w11,[x1,#0x1f]
    cmp w11,w22
    cset w11,ne
    str w10,[x8,#100]
    str w11,[x8,#104]
    orr w17,w10,w11,lsl #1
    str w17,[x8,#76]
    match_paint x29
    orr w10,w17,#8
    str w10,[x8,#76] // matched=8, plain=1, has token=2
    b 1f
90: tbz w4,#4,2f
1:  restore
    b 98f+4
2:  restore
    finish glass_path

// Observe only: replay the original TBZ after restoring all scratch state.
begin need_light,4
    tbnz w0,#4,1f
    count 108 // Dart true
    b 90f
1:  count 112 // Dart false
90: restore
    tbz w0,#4,98f+4
    finish need_light

// Override only this return from isHighLightEnabled, before saving x0.
begin glass_light,4
    foreground_light
    paint_parent 0x4a08
    add x0,x22,#0x20
90: restore
    stur x0,[x29,#-24]
    finish glass_light

// applyTo reads a valid stroke token at config+a3 even for PP[80798].
// Force the argument, not the shared config. No raw Dart references retained.
begin glass_apply,4
    foreground_light
    paint_parent 0x4a34
    ldr w10,[x8,#76]
    tbz w2,#4,1f
    orr w10,w10,#4 // incoming config disabled
    str w10,[x8,#76]
1:  add x2,x22,#0x20
    count 64
90: restore
    ldur d0,[x0,#0xb]
    finish glass_apply

// PP[41ef8] also multiplies shortcut dimension at 18f28d8 (ratio).
begin glass_radius,4
    foreground_light
    match_paint x29
    fcvtzu w10,d0,#16
    str w10,[x8,#68]
    tbz w9,#3,90f
    ratio d0
90: restore
    fcvt s1,d0
    finish glass_radius

// FP-8 is overwritten at 19e88dc and 19e8944. Re-read the closure
// argument and its context exactly as at 19e873c, including after GC.
.macro desktop_frame
    frame_style
    ldr x13,[x29,#0x10]
    ldur w13,[x13,#0x17]
    expand x13,w13
    ldur w13,[x13,#0xf]
    expand x13,w13
    ldur w13,[x13,#0x2b]
    expand x13,w13
    shortcut x13
.endm
begin bg_show,4
    desktop_frame
    add x0,x22,#0x20
    count 120
90: restore
    mov x2,x0
    finish bg_show

.macro steady name,src
begin \name,4
    desktop_frame
    fmov d0,#1.0
    restore
    b 98f
90: restore
    ldur d0,[\src,#7]
    finish \name
.endm
steady bg_scale,x0
steady bg_opacity,x1

// FP-0x18 is the receiver reloaded at 19e8df0 after allocation.
// Never cache a Dart pointer across calls. FP-8 is reused for the child.
.macro drop_target
    frame_style
    mov w13,w12 // zero-based style; shortcut clobbers x12
    ldur x10,[x29,#-0x18]
    ldur w10,[x10,#0x2b]
    expand x10,w10
    shortcut x10
.endm
begin drop_keep,4
    drop_target
    tbnz w0,#4,1f
    count 128
1:  restore
    b 98f+4
90: restore
    tbnz w0,#4,98f+4
    finish drop_keep

// Store exact IEEE-754 constants without touching d0 or FP rounding state.
.macro store_double bits,offset
    movz x11,#(\bits & 0xffff)
    movk x11,#((\bits >> 16) & 0xffff),lsl #16
    movk x11,#((\bits >> 32) & 0xffff),lsl #32
    movk x11,#((\bits >> 48) & 0xffff),lsl #48
    stur x11,[x0,#\offset]
.endm
begin drop_opacity,4
    drop_target
    cbnz w13,90f
    store_double 0x3fe7ae147ae147ae,0xf // 0.74
    count 132
    b 1f
90: stur d0,[x0,#0xf]
1:  restore
    finish drop_opacity

begin drop_scale,4
    drop_target
    cbz w13,3f // full bleed: leave native matrix untouched
    cmp w13,#1
    b.ne 2f
    store_double 0x3feae147ae147ae1,0x1b // 0.84
    b 1f
2:  store_double 0x3fed70a3d70a3d71,0x1b // 0.92
1:  // Explicit T*S bypasses scalar scale; keep native translation.
    ldur x10,[x29,#-0x10]
    ldur w10,[x10,#7]
    add x10,x10,x28,lsl #32
    fmov d30,x11
    ldur d31,[x10,#0x17]
    fmul d31,d31,d30
    stur d31,[x10,#0x17]
    ldur d31,[x10,#0x3f]
    fmul d31,d31,d30
    stur d31,[x10,#0x3f]
    b 5f
3:  stur d0,[x0,#0x1b]
5:  count 124
    b 4f
90: stur d0,[x0,#0x1b]
4:  restore
    finish drop_scale

// Same canonical Alignment.center as AnimatedSwitcher.defaultLayoutBuilder
// (0x1441484). RenderHyperTransform uses actual RenderBox.size even for
// raw matrices. No cached Dart pointer, guessed icon dimensions or origin.
begin drop_alignment,4
    drop_target
    cbz w13,90f
    add x10,x27,#8,lsl #12
    ldr x10,[x10,#0x3c8]
    stur w10,[x0,#0x33]
    b 1f
90: stur w1,[x0,#0x33]
1:  restore
    finish drop_alignment
