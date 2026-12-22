package io.maga.hyperos.dualwallpaper

internal object DualWallpaperShaders {
    const val vertex = """#version 300 es
out highp vec2 uv;
void main() {
    uv = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(uv*2.0-1.0,0.0,1.0);
}
"""
    private const val preamble = """#version 300 es
precision highp float;
in vec2 uv;
out vec4 frag;
uniform float uShadow;
uniform float uSaturation;
uniform bool uApplyPost;
uniform vec4 uVisibleRect;
vec2 screenUv() {
    return clamp((uv - uVisibleRect.xy) / uVisibleRect.zw, vec2(0.0), vec2(1.0));
}
vec4 finishColor(vec3 c) {
    if (uApplyPost) {
        float lumi = dot(vec3(0.2125, 0.7154, 0.0721), c);
        c = mix(vec3(lumi), c, clamp(uSaturation, 0.8, 1.3));
        vec2 n = fract(vec2(52.982,37.319)*fract(dot(gl_FragCoord.xy,vec2(.06711056,.00583715))));
        c = clamp(c * clamp(uShadow, 0.5, 1.0) + (n.x - n.y) / 255.0, 0.0, 1.0);
    }
    return vec4(c, 1.0);
}
vec2 bounded(vec2 p) { return clamp(p,vec2(.001),vec2(.999)); }
"""
    const val composite = preamble + """
uniform sampler2D uTexFrom, uTexTo;
uniform vec4 uCropFrom, uCropTo;
uniform float uMix, uFlow, uChromatic, uGlow, uSwirl, uTime, uAspect, uDirection;
uniform int uStyle;
float hash(vec2 p) {
    vec3 q = fract(p.xyx*vec3(.1031,.1030,.0973));
    q += dot(q,q.yzx+33.33);
    return fract((q.x+q.y)*q.z);
}
// Cubic value noise and its analytic curl, no finite-difference samples.
vec3 field(vec2 p) {
    vec2 i=floor(p), f=fract(p), s=f*f*(3.0-2.0*f), d=6.0*f*(1.0-f);
    float a=hash(i), b=hash(i+vec2(1,0))-a, c=hash(i+vec2(0,1))-a;
    float k=hash(i+1.0)-a-b-c;
    return vec3((c+k*s.x)*d.y,-(b+k*s.y)*d.x,a+b*s.x+c*s.y+k*s.x*s.y-.5);
}
vec3 prism(sampler2D tex, vec2 p, vec4 crop, vec2 split) {
    p=p*crop.xy+crop.zw;
    split*=crop.xy;
    return vec3(texture(tex,bounded(p+split)).r,texture(tex,bounded(p)).g,texture(tex,bounded(p-split)).b);
}
void main() {
    // Both GLUtils and the OEM store the top bitmap row at v=0.
    vec2 sUv = screenUv();
    vec2 p = vec2(sUv.x, 1.0 - sUv.y);
    if (uFlow==0.0 && (uMix==0.0 || uMix==1.0)) {
        vec3 c = uMix==1.0 ? texture(uTexTo,bounded(p*uCropTo.xy+uCropTo.zw)).rgb
                            : texture(uTexFrom,bounded(p*uCropFrom.xy+uCropFrom.zw)).rgb;
        frag=finishColor(c); return;
    }
    vec2 aspect=vec2(uAspect,1), q=(p-.5)*aspect;
    vec2 v;
    float noise;
    if (uStyle==0) {
        vec2 domain=q*3.15+vec2(-uTime*.9,uTime*.57);
        vec3 f=field(domain)+.46*field(domain*2.06+vec2(4.1,uTime));
        v=f.xy+vec2(.24,.06); noise=f.z-.18*q.x;
    } else if (uStyle==1) {
        float r2=dot(q,q), a=uSwirl*exp(-r2*1.8);
        v=vec2(-q.y,q.x)*4.8*exp(-r2*1.8)+q*.48;
        noise=.3*sin(15.0*r2-5.0*uTime);
        float theta=a*uDirection;
        float c=cos(theta), s=sin(theta);
        q *= 1.0-.055*uFlow;
        vec2 qa=mat2(c,s,-s,c)*q, qb=mat2(c,-s,s,c)*q;
        // Separate rotations preserve circular contours rather than shearing them.
        p=.5+(qa+qb)*.5/aspect;
        v=(qa-qb)*.5/(.105*max(.00001,uFlow))*uDirection;
    } else {
        float wave=sin(dot(q,vec2(5,3))+uTime*5.0+sin(q.y*6.0));
        v=vec2(.25,wave*.55); noise=.23*wave-.28*(q.x+q.y);
    }
    v=v*uDirection/aspect;
    float m=clamp(uMix+noise*4.0*uMix*(1.0-uMix)*.57,0.0,1.0);
    vec2 warp=v*.105*uFlow, split=v*uChromatic;
    vec3 a=prism(uTexFrom,p+warp,uCropFrom,split);
    vec3 b=prism(uTexTo,p-warp,uCropTo,-split);
    vec3 rgb=sqrt(mix(a*a,b*b,m));
    float front=4.0*m*(1.0-m);
    vec3 silk=.62+.38*cos(vec3(0,2,4)+noise*6.0+uTime*4.0);
    rgb+=front*uGlow*(silk*(1.0-rgb)+(rgb-vec3(dot(rgb,vec3(.21,.72,.07))))*.48);
    frag=finishColor(rgb);
}
"""
    const val kawase = preamble + """
uniform sampler2D uSource, uOriginal;
uniform vec2 uStep;
uniform bool uUp;
uniform float uSoft;
vec3 tap(vec2 center, vec2 offset) { return texture(uSource,bounded(center+offset*uStep)).rgb; }
void main() {
    vec2 sUv = screenUv();
    vec3 corners=tap(sUv,vec2(-1,-1))+tap(sUv,vec2(1,-1))+tap(sUv,vec2(-1,1))+tap(sUv,vec2(1,1));
    vec3 rgb;
    if (uUp) {
        rgb=(2.0*corners+tap(sUv,vec2(-2,0))+tap(sUv,vec2(2,0))+tap(sUv,vec2(0,2))+tap(sUv,vec2(0,-2)))/12.0;
    } else rgb=(corners+4.0*tap(sUv,vec2(0)))*.125;
    if (uApplyPost && uSoft<1.0) rgb=mix(texture(uOriginal,bounded(sUv)).rgb,rgb,uSoft);
    frag=finishColor(rgb);
}
"""
}
