#include "inline_hook.h"
#include "image_guard.h"
#include "wms_client.h"
#define TEMPLATE(name) extern "C" const uint8_t name[],name##_end[]
TEMPLATE(cover_w); TEMPLATE(cover_h); TEMPLATE(height_a); TEMPLATE(height_b);
TEMPLATE(width_a); TEMPLATE(width_b); TEMPLATE(handle); TEMPLATE(controller);
TEMPLATE(mapped_type); TEMPLATE(commit); TEMPLATE(spec_fixed); TEMPLATE(spec_dynamic);
TEMPLATE(cover_early); TEMPLATE(title_hide); TEMPLATE(title_spacer); TEMPLATE(title_padding); TEMPLATE(title_height);
TEMPLATE(handle_init); TEMPLATE(handle_sync);
TEMPLATE(handle_left); TEMPLATE(handle_top);
TEMPLATE(vsync_ha);
TEMPLATE(vsync_wa);
TEMPLATE(vsync_hb);
TEMPLATE(vsync_wb);
TEMPLATE(drawable_h);
TEMPLATE(drawable_w);
TEMPLATE(image_w);
TEMPLATE(image_h);
TEMPLATE(outer_span);
TEMPLATE(drag_rebuild);
#define SITE(name,va,...) {va,{__VA_ARGS__},name,name##_end}
static const Site points[]={
    SITE(cover_early,0x17fe30c,0xb846b001,0x8b1c8021,0xfc417020,0xf85f83a1),
    {0x16d0970,{0xb84fb001,0x8b1c8021,0xf9402370,0x6b10003f},title_hide,title_hide_end,0x16d09ac},
    {0x16d0468,{0xf85f83a0,0xb84fb001,0x8b1c8021,0xf9402370},title_padding,title_padding_end,0x16d0458},
    SITE(title_spacer,0x16d0170,0xb800f010,0xf85d03a1,0xb8013001,0xf85e83a1),
    SITE(title_height,0x16d0d94,0xfc007000,0xf81d83a0,0x941476be,0xaa0003e2),
    SITE(cover_w,0xa6a408,0xfc40f000,0xd65f03c0,0xa9bf79fd,0xaa0f03fd),
    SITE(cover_h,0xa6a43c,0xfc417000,0xd65f03c0,0xa9bf79fd,0xaa0f03fd),
    SITE(height_a,0x198406c,0xfc007001,0xf85f83a1,0xb80cf020,0x385ff030),
    SITE(height_b,0x1984218,0xfc007001,0xf85f83a1,0xb80e3020,0x385ff030),
    SITE(width_a,0x1996a38,0xfc007001,0xf85f83a1,0xb80cb020,0x385ff030),
    SITE(width_b,0x1996b84,0xfc007001,0xf85f83a1,0xb80df020,0x385ff030),
    SITE(handle,0x138c460,0x36200060,0xf85f03a3,0x14000003,0xf85f03a3),
    {0x1d97ab8,{0xfc42b040,0xfc077060,0xfc433040,0xfc07f060},handle_init,handle_init_end,0x1d97ad8},
    SITE(handle_sync,0x1d7f850,0xb8483001,0x8b1c8021,0xf9402370,0x6b10003f),
    {0xb5d914,{0xfc40f000,0x4ea01c01,0xf85f03a0,0x14000003},handle_left,handle_left_end,0xb5d918},
    {0xb5d5bc,{0x6e201c00,0x14000005,0xfc47f000,0xfc417021},handle_top,handle_top_end,0xb5d5d4},
    SITE(controller,0xb619b0,0xaa1d03ef,0xa8c179fd,0xd65f03c0,0xa9bf79fd),
    SITE(spec_fixed,0x17fd61c,0xd2800042,0x910082c3,0xf940a364,0x97c6782b),
    SITE(spec_dynamic,0x17fd6a8,0xaa0003e2,0x910082c3,0xf940a364,0x97c67808),
    SITE(mapped_type,0x1a0e520,0xaa0003e2,0x937f7840,0xeb80045f,0x54000060),
    SITE(commit,0x1a0eea0,0xf8027001,0xf85f83a1,0x97be4aee,0x37200160),
    SITE(vsync_ha,0x1cf0aa8,0xfc007000,0xb80cf060,0x385ff070,0x385ff011),
    SITE(vsync_wa,0x1cf0aec,0xfc007001,0xb80cb060,0x385ff070,0x385ff011),
    SITE(vsync_hb,0x1cf0edc,0xfc007001,0xb80e3060,0x385ff070,0x385ff011),
    SITE(vsync_wb,0x1cf0f20,0xfc007000,0xb80df060,0x385ff070,0x385ff011),
    SITE(drawable_h,0x18c528c,0xfc007000,0xb80cf060,0x385ff070,0x385ff011),
    SITE(drawable_w,0x18c52d4,0xfc007000,0xb80cb060,0x385ff070,0x385ff011),
    SITE(image_w,0x1b79a48,0xfc007000,0xf85f03a1,0xfc407020,0xfc00f000),
    SITE(image_h,0x1b79a54,0xfc00f000,0xfc5d83a0,0xa9460b41,0x91004021),
    SITE(outer_span,0x17fdac0,0xf85f83a2,0xfc5e03a1,0xfc5d83a0,0xd37ff823),
    {0xa6a758,{0x54003e80,0xf85f03a0,0x6b16001f,0x54000061},drag_rebuild,drag_rebuild_end,0xa6af28},
};
int install_home(uintptr_t bias) {
    if (!verify_image(bias)) return 2;
    state.bias=bias;
    return install(bias,points)?0:3;
}
