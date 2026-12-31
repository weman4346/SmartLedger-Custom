package com.smartledger.ui.home

/** Texture coordinates are top-down, matching BitmapFactory, the Compose stage and the wipe. */
internal object LavenderGlShaders {
    const val QUAD = """#version 300 es
        precision highp float;
        uniform float uHeight;
        out vec2 uv;
        void main() {
            uv = vec2(gl_VertexID & 1, gl_VertexID >> 1);
            gl_Position = vec4(2.0*uv.x-1.0, (1.0-uv.y)*uHeight*2.0-1.0, 0.0, 1.0);
        }
    """

    const val SKY = """#version 300 es
        precision highp float;
        in vec2 uv;
        uniform sampler2D uPlate;
        uniform vec2 uCover, uTilt;
        uniform vec4 uWindLR;
        uniform bool uSweeping;
        uniform vec4 uSweepPos[6];
        uniform vec2 uSweepDir[6];
        uniform float uTime, uPhase, uGust, uWake, uWide;
        out vec4 color;

        // xy is displacement, z is the light on the crest. All harmonics repeat at 16 pi.
        vec3 windWave(vec2 q, vec2 axis, float phase) {
            float along = dot(q,axis);
            float across = dot(q,vec2(-axis.y,axis.x));
            float front = 21.0*along - 1.5*phase + 1.15*sin(9.0*across - 0.5*phase);
            float fold = 43.0*along - 2.5*phase + 0.85*sin(front) + 0.7*sin(16.0*across);
            float fringe = 86.0*along - 4.0*phase + 1.2*sin(fold) + 0.6*sin(front);
            float swell = sin(front) + 0.45*sin(fold) + 0.22*sin(fringe);
            float crest = smoothstep(0.36,1.52,swell);
            vec2 bend = axis*(0.0032+0.0085*swell) + vec2(0.0,0.0027*cos(front)+0.0012*cos(fold));
            return vec3(bend,0.105*crest + 0.035*max(0.0,sin(fringe)));
        }

        void main() {
            // Overscan is part of uCover. Anchor the ripple and sun to the illustration.
            float breath = sin(uTime * 0.31415927);
            vec2 p = 0.5 + uCover * ((uv-0.5)*(1.0-0.003*breath) + uTilt);
            // A very wide viewport would otherwise crop the top of the spire.
            p.y -= max(0.0, 0.14 - 0.40*uCover.y);
            vec2 ripple = vec2(0.0);
            float light = 0.0;
            float silver = 0.0;
            if (p.y > 0.578) {
                float depth = smoothstep(0.578, 0.78, p.y);
                float a = dot(p, vec2(17.0,44.0)) - uPhase;
                float b = dot(p, vec2(43.0,78.0)) - 2.0*uPhase + 0.75*sin(a);
                float c = dot(p, vec2(82.0,177.0)) - 3.0*uPhase + 1.1*sin(b);
                float wave = sin(a) + 0.46*sin(b) + 0.24*sin(c);
                float windMag = max(uWindLR.x,uWindLR.z);
                float breeze = uGust * (1.0-windMag);
                ripple = depth * (1.0 + 1.65*breeze) * vec2(0.0028*wave, 0.00082*cos(b));
                light = depth*(0.018+0.024*breeze) * max(0.0, wave);
                if (windMag > 0.0 || uSweeping) {
                    vec2 aspect = uCover * vec2(1.0,1.5);
                    aspect /= min(aspect.x,aspect.y);
                    vec2 q = (uv-0.5)*aspect;
                    vec3 gust = vec3(0.0);
                    if (uWindLR.x > 0.0) gust += uWindLR.x*windWave(q,vec2(1.0,-0.16),uWindLR.y);
                    if (uWindLR.z > 0.0) gust += uWindLR.z*windWave(q,vec2(-1.0,-0.16),uWindLR.w);
                    vec2 bend = gust.xy;
                    silver = gust.z;
                    if (uSweeping) {
                        for (int i=0; i<6; ++i) {
                            vec4 pulse = uSweepPos[i];
                            if (pulse.w <= 0.0) continue;
                            vec2 axis = uSweepDir[i];
                            float age = pulse.z;
                            vec2 delta = (uv-pulse.xy)*aspect - axis*(0.32*age);
                            float r2 = dot(delta,delta);
                            if (r2 > 0.25) continue;
                            float r = sqrt(r2);
                            float radius = 0.055 + 0.25*age;
                            float edge = (r-radius)*19.0;
                            float ring = exp(-edge*edge)*cos(2.1*edge);
                            float core = exp(-r2*58.0);
                            float power = pulse.w * smoothstep(0.0,0.055,age);
                            bend += power*(0.0048*axis*core + 0.0024*ring*delta/max(r,0.01));
                            silver += power*(0.032*core + 0.046*max(0.0,ring));
                        }
                    }
                    float field = smoothstep(0.578,0.694,p.y);
                    // Inverse texture lookup: subtract the desired visible displacement.
                    ripple -= bend * vec2(1.0,0.666667) * field;
                    silver = field * min(0.235,silver);
                }
                // Saturate smoothly toward 0.018 UV. Keep the same overscan fade at rest.
                float size = length(ripple);
                if (size > 0.014) ripple *= (0.018-0.000016/(size-0.010))/size;
                ripple *= clamp((min(p,1.0-p)-0.002)/0.018, 0.0, 1.0);
            }
            // Undeformed gradients also lock the mip level on the last row of sky.
            vec3 rgb = textureGrad(uPlate, p + ripple, dFdx(p), dFdy(p)).rgb;
            rgb += light*vec3(1.0,0.72,0.92) + silver*vec3(0.88,0.81,1.0);

            // Composite the corona only in the air above and alongside the highest spire.
            if (p.y < 0.445) {
                vec2 d = (p - vec2(0.493,0.382)) * vec2(1.0,1.5);
                float r = length(d);
                float angle = atan(d.y,d.x+0.000001);
                float fan = 0.5 + 0.5*cos(13.0*angle + 0.33*breath + sin(7.0*angle));
                float shafts = fan*fan*(0.62 + 0.38*cos(31.0*angle - uTime*0.15707963));
                float air = 1.0 - smoothstep(0.37,0.445,p.y);
                air *= 1.0 - smoothstep(0.35,0.39,p.y)*(1.0-smoothstep(0.004,0.022,abs(p.x-0.485)));
                float corona = (0.19*exp(-r*14.0) + 0.14*shafts*exp(-r*5.5))*air;
                rgb += vec3(1.0,0.95,0.81)*corona*(0.90+0.13*breath+0.40*uWake);
            }

            float lower = smoothstep(0.44,0.535,uv.y);
            float reading = max(lower, uWide*smoothstep(0.39,0.55,uv.x));
            color = vec4(mix(rgb,vec3(0.085,0.032,0.225),reading*0.36*uWake),1.0);
        }
    """

    const val STALKS = """#version 300 es
        precision highp float;
        in vec2 uv;
        uniform sampler2D uPlate;
        uniform vec2 uTilt;
        uniform vec4 uWindLR;
        uniform float uPhase, uGust, uWake, uSpan;
        out vec4 color;
        void main() {
            float h = 1.0 - uv.y;
            // Bend the two sprays together before mapping the clear space between them.
            float flex = smoothstep(0.0,1.0,h);
            float flutter = sin(33.0*uv.x + 5.0*h - 3.0*uPhase);
            float signedLean = uWindLR.x - uWindLR.z;
            float windMag = max(uWindLR.x,uWindLR.z);
            float lean = flex*(signedLean*(0.098+0.009*sin(2.0*uPhase+h)) + 0.013*windMag*flutter);
            float col = uv.x - lean/uSpan;
            float x = sign(col-0.5)*max(0.0,0.438-min(col,1.0-col)*uSpan);
            float a = dot(vec2(x+0.5,uv.y),vec2(9.5,1.3)) - uPhase;
            float sway = flex * (0.008+0.014*uGust) *
                (0.74*sin(a)+0.26*sin(2.0*a+4.0*(x+0.5)));
            vec2 p = vec2(0.5+x+sway, uv.y) + uTilt*h*2.2;
            // Android uploads premultiplied RGBA. Keep transparent texels neutral.
            float boundary = smoothstep(0.0,0.014,min(p.x,1.0-p.x));
            color = texture(uPlate,p)*smoothstep(0.0,0.052,abs(x))*boundary*(1.0-0.22*uWake);
        }
    """

    const val DRIFT = """#version 300 es
        precision highp float;
        uniform vec2 uSize, uTilt, uAdvection;
        uniform vec3 uBurst;
        uniform vec4 uWindLR;
        uniform float uFieldTop;
        uniform vec4 uEmitPos[8];
        uniform vec2 uEmitDir[8];
        uniform float uTime, uPhase, uGust, uWake;
        out vec2 local;
        flat out vec4 tint;
        flat out float pollen;
        float hash(float n) {
            vec3 p = fract(vec3(n) * vec3(0.1031,0.11369,0.13787));
            p += dot(p,p.yzx+19.19);
            return fract((p.x+p.y)*p.z);
        }
        void main() {
            float id = float(gl_InstanceID)+1.0;
            bool fingertip = gl_InstanceID >= 222;
            bool newborn = gl_InstanceID >= 204 && !fingertip;
            bool field = gl_InstanceID < 204 && (gl_InstanceID % 3) == 0;
            float signedLean = uWindLR.x - uWindLR.z;
            float windMag = max(uWindLR.x,uWindLR.z);
            pollen = (newborn || fingertip) ? 0.0 : step(62.0, id);
            float seed = hash(id+3.0);
            float z = hash(id+118.0);
            float phase = uPhase / 50.26548246;
            float turn = 6.2831853*seed + uTime*0.15707963*(3.0+floor(7.0*z));
            float travel = phase*(1.0+floor(z*3.0));
            vec2 center = vec2(hash(id+31.0)+travel,
                hash(id+71.0)-phase + 0.024*sin(turn*0.5+seed) - 0.044*uGust*(0.3+z));
            center += vec2(0.018*cos(turn*0.5),0.012*sin(turn)) - uTilt*(1.0+1.6*z);
            // Keep sky motes wind-independent. Integer layers wrap as travel crosses a tile.
            if (field) center += uAdvection * (1.0+floor(2.0*z));
            center = fract(center);
            center.x = center.x*1.12-0.06;
            center.y = field ? mix(uFieldTop-0.06,1.06,center.y) : mix(-0.06,uFieldTop+0.06,center.y);
            float burst = (1.0-pollen)*uGust;
            float radius = min(uSize.x,uSize.y) * mix(0.0125,0.0055,pollen)
                * (0.46 + 0.94*z*z) * (1.0+0.3*burst);
            float lift = 1.0;
            if (field) radius *= 1.0 + windMag*(0.11+0.05*sin(turn+seed));
            if (fingertip) {
                int n = gl_InstanceID - 222;
                int slot = n / 12;
                vec4 source = uEmitPos[slot];
                if (source.w <= 0.0 || source.z >= 1.0) {
                    gl_Position = vec4(2.0,2.0,0.0,1.0);
                    return;
                }
                vec2 dir = uEmitDir[slot];
                vec2 side = vec2(-dir.y,dir.x);
                // Two warm glints ride each group of ten tumbling petals.
                bool glint = (n % 6) == 5;
                pollen = glint ? 2.0 : 0.0;
                float t = source.z;
                float launch = 1.0 - pow(1.0-t,3.0);
                float azimuth = 2.399963*float(n) + seed;
                float spin = azimuth + t*(6.0 + 7.0*seed);
                float arc = sin(3.14159265*t);
                float speed = 0.11 + 0.36*hash(id+49.0);
                vec2 path = dir*speed*launch;
                path += side*(0.16*sin(azimuth)*launch + 0.108*arc*sin(spin));
                path += dir*(0.079*arc*cos(spin));
                path.y -= (0.12+0.28*z)*(0.60*launch + 0.40*t);
                vec2 origin = vec2(source.x,max(source.y,uFieldTop+0.10));
                center = origin + path*min(uSize.x,uSize.y)/uSize;
                turn = azimuth + t*(6.0+10.0*z);
                radius = min(uSize.x,uSize.y) * (glint ? 0.014 : 0.023)
                    * (0.68 + 0.78*z);
                lift = smoothstep(0.0,0.065,t)*(1.0-smoothstep(0.47,1.0,t));
                // A slot retiring early loses opacity without changing its flight path.
                lift *= min(1.0,source.w/max(0.001,1.0-t));
            } else if (newborn) {
                // An expanding, wind-swept curl leaves the sprig as the letter lifts away.
                float t = clamp((uBurst.z - 0.09*seed)/(0.76+0.14*z),0.0,1.0);
                float spread = 1.0 - pow(1.0-t,3.0);
                float a = 2.399963*id + spread*(0.6+z);
                vec2 offset = vec2((0.14+0.19*z)*sin(a)+0.19*t,
                                   (0.06+0.085*z)*cos(a)-0.14*t-0.07*seed);
                center = uBurst.xy + spread*offset*min(uSize.x,uSize.y)/uSize;
                lift = smoothstep(0.0,0.15,t)*(1.0-smoothstep(0.45,1.0,t));
                radius *= 1.30;
            }
            local = vec2(gl_VertexID & 1, gl_VertexID >> 1)*2.0-1.0;
            vec2 q = local;
            if (pollen < 0.5) {
                // Two independent rotations and perspective foreshorten the petal as it turns.
                float pitch = turn*1.5 + 3.0*seed;
                float yaw = turn + uPhase;
                vec3 v = vec3(q.x,0.50*q.y*cos(pitch),0.50*q.y*sin(pitch));
                v.xz = mat2(cos(yaw),sin(yaw),-sin(yaw),cos(yaw))*v.xz;
                float roll = turn*0.5 + 0.9*uGust + (field ? 0.36*signedLean : 0.0);
                q = mat2(cos(roll),sin(roll),-sin(roll),cos(roll))*v.xy/(1.0+v.z*0.22);
            }
            vec3 hue = mix(vec3(0.66,0.41,0.98),vec3(1.0,0.79,0.94),seed);
            float sparkle = 0.70+0.30*sin(turn*2.0);
            float a = mix(0.38+0.36*z,0.40+0.44*seed,pollen)*sparkle;
            a = (a+0.34*burst)*(1.0-0.55*uWake*smoothstep(0.42,0.63,center.y));
            if (field) a *= 1.0 + 0.15*windMag*sparkle;
            if (newborn) a = 0.94*lift;
            if (fingertip) {
                hue = mix(vec3(0.43,0.16,0.85),vec3(0.85,0.65,1.0),smoothstep(0.0,0.62,seed));
                hue = mix(hue,vec3(1.0,0.69,0.81),smoothstep(0.56,0.88,seed));
                a = lift * (pollen > 1.5 ? sparkle : 0.97);
            }
            // Fade before a gust-driven quad could touch a protected pixel.
            if (field || fingertip) a *= smoothstep(0.0,0.05,center.y-uFieldTop-1.6*radius/uSize.y);
            else if (!newborn) a *= 1.0-smoothstep(uFieldTop,uFieldTop+0.06,center.y);
            tint = vec4(mix(hue,vec3(1.0,0.965,0.78),min(1.0,pollen)), min(a,1.0));
            vec2 pos = center + q*radius/uSize;
            gl_Position = vec4(pos*vec2(2.0,-2.0)+vec2(-1.0,1.0),0.0,1.0);
        }
    """

    const val PETAL = """#version 300 es
        precision highp float;
        in vec2 local;
        flat in vec4 tint;
        flat in float pollen;
        out vec4 color;
        void main() {
            vec2 p = local;
            float a;
            vec3 rgb;
            if (pollen > 0.5) {
                float r2 = dot(p,p);
                a = exp(-18.0*r2)+0.23*exp(-3.5*r2);
                if (pollen > 1.5) {
                    vec2 rays = abs(p);
                    a += exp(-17.0*min(rays.x,rays.y))*(1.0-smoothstep(0.0,1.0,r2));
                }
                rgb = tint.rgb;
            } else {
                p.y += 0.22*(1.0-p.x*p.x);
                float edge = length(vec2(p.x,p.y/(0.70+0.24*p.x)));
                a = 1.0-smoothstep(0.76,1.0,edge);
                rgb = mix(tint.rgb,vec3(1.0,0.965,1.0),0.5*smoothstep(-0.1,0.65,p.y));
                rgb += vec3(0.14,0.10,0.12) * exp(-24.0*abs(p.y+0.08)) * (1.0-p.x*p.x);
            }
            a = min(1.0,a*tint.a);
            color = vec4(rgb*a,a);
        }
    """
}
