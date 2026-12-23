/* Original 1027EADO bodies. Metres, +Z forward. The door panels, wheels and
   glass are separate parts. Only the chosen vehicle is built. */
function makeTouringBody(T, kind) {
  'use strict';
  var suv = kind === 'suv',
    sport = kind === 'sport',
    estate = kind === 'estate';
  if (!suv && !sport && !estate) throw new Error('Unknown vehicle style');
  var car = new T.Group(),
    clips = [],
    index = 0;
  function finish(c, metal, rough) {
    var m = new T.MeshStandardMaterial({ color: c, metalness: metal, roughness: rough, side: T.DoubleSide });
    if (Number(T.REVISION) < 152) m.color.convertSRGBToLinear();
    return m;
  }
  var paint = finish(0x73868e, 0.54, 0.225),
    chrome = finish(0xb6c0ca, 0.78, 0.21);
  var trim = finish(0x21292f, 0.26, 0.44),
    rubber = finish(0x151618, 0.05, 0.72);
  var black = finish(0x080c10, 0.18, 0.43),
    glass = finish(0x182636, 0.29, 0.209),
    alloy = finish(0x626c77, 0.6, 0.36);
  var red = finish(0xcc1625, 0.33, 0.22),
    white = finish(0xe0f7ff, 0.23, 0.14);
  red.emissive.setHex(0x660009);
  white.emissive.setHex(0x526679);
  function add(parent, shape, mat, x, y, z, name) {
    var object = shape ? new T.Mesh(shape, mat) : new T.Group();
    object.position.set(x, y, z);
    object.name = name || (mat === paint ? 'CarPaint_' : 'Part_') + ++index;
    parent.add(object);
    return object;
  }
  function box(parent, mat, x, y, z, w, h, d, name) {
    return add(parent, new T.BoxGeometry(w, h, d), mat, x, y, z, name);
  }
  function group(parent, x, y, z, name) {
    return add(parent, null, null, x, y, z, name);
  }
  function motion(group, clip, property, a, b) {
    clips.push(
      new T.AnimationClip(clip, 1, [
        new T.NumberKeyframeTrack(group.name + '.' + property, [0, 0.5, 1], [a, (a + b) / 2, b]),
      ]),
    );
  }
  function mesh(parent, mat, vertices, faces, name) {
    var g = new T.BufferGeometry();
    g.setAttribute('position', new T.Float32BufferAttribute(vertices, 3));
    g.setIndex(faces);
    g.computeVertexNormals();
    return add(parent, g, mat, 0, 0, 0, name);
  }
  function grid(parent, mat, n, m, point, name) {
    var v = [],
      f = [];
    for (var i = 0; i <= n; i++)
      for (var j = 0; j <= m; j++) {
        var p = point(i / n, j / m);
        v.push(p[0], p[1], p[2]);
        if (i < n && j < m) {
          var a = i * (m + 1) + j,
            b = a + m + 1;
          f.push(a, b, b + 1, a, b + 1, a + 1);
        }
      }
    return mesh(parent, mat, v, f, name);
  }
  const { sin, cos, abs, exp, sqrt, PI, pow, max, min } = Math;
  const lerp = (a, b, t) => a + (b - a) * t,
    sq = (x) => x * x,
    bump = (x) => exp(-x * x);
  const clamp = (x) => max(0, min(1, x)),
    smooth = (x) => clamp(x) ** 2 * (3 - 2 * clamp(x));
  const W = sport ? 0.972 : suv ? 0.996 : 0.94,
    R = sport ? 0.346 : suv ? 0.395 : 0.353;
  const base = sport ? 0.137 : suv ? 0.228 : 0.164,
    arch = R + (suv ? 0.061 : 0.036);
  const nose = suv ? 2.31 : 2.365,
    rear = estate ? -2.48 : suv ? -2.24 : -2.3;
  const axle = estate ? 1.435 : suv ? 1.379 : 1.413;
  const belt = sport ? 0.915 : suv ? 1.124 : 0.99,
    crown = sport ? 1.318 : suv ? 1.787 : 1.452;
  const edge = axle - arch,
    split = sport ? -0.3 : suv ? -0.026 : -0.094;
  const satin = finish(0x454c54, 0.76, 0.26),
    grille = finish(0x080a0b, 0.1, 0.65);
  const ceramic = finish(0x40454b, 0.65, 0.55),
    DRL = finish(0xcfe8ff, 0.3, 0.2);
  DRL.emissive.setHex(0x8195a9);
  function path(parent, mat, fn, r, n = 24, name) {
    const points = [];
    for (let k = 0; k <= n; k++) points.push(new T.Vector3(...fn(k / n)));
    const curve = new T.CatmullRomCurve3(points);
    return add(parent, new T.TubeGeometry(curve, n, r, 6, false), mat, 0, 0, 0, name);
  }
  // A softbox and a narrow horizon reflection keep the curved panels legible
  // when the device cannot use the optional environment map.
  function studio(m, amount) {
    m.customProgramCacheKey = () => 'coach' + amount;
    m.onBeforeCompile = function (shader) {
      const key = '#include <opaque_fragment>';
      const anchor = shader.fragmentShader.includes(key) ? key : '#include <output_fragment>';
      shader.fragmentShader = shader.fragmentShader.replace(
        anchor,
        [
          'vec3 coachR = reflect(-normalize(vViewPosition), normal);',
          'float coachH = coachR.y + coachR.x * 0.125;',
          'float coachStrip = smoothstep(0.07,0.15,coachH)*(1.0-smoothstep(0.15,0.55,coachH));',
          'float coachFill = smoothstep(0.56,0.8,coachH)*(1.0-smoothstep(0.8,0.97,coachH));',
          'outgoingLight *= 0.71+0.28*smoothstep(-0.22,0.5,coachH);',
          'outgoingLight += vec3(0.81,0.90,1.0)*' + amount + '*(coachStrip+0.38*coachFill);',
          anchor,
        ].join('\n'),
      );
    };
  }
  studio(paint, 0.076);
  studio(glass, 0.045);
  // The last few centimetres of each wing wrap into the bumper. Grilles,
  // lamps and trim use exactly the same surface as the sheet metal.
  function shoulder(z) {
    return (
      belt -
      0.035 * z +
      0.033 * bump((z - axle) / 0.39) +
      0.035 * bump((z + axle) / 0.5) -
      (sport ? 0.206 : suv ? 0.104 : 0.144) * sq(max(0, z - 1.43)) -
      0.097 * sq(max(0, -z - 1.76))
    );
  }
  function half(z) {
    return (
      W +
      0.025 * bump((z - axle) / 0.43) +
      (sport ? 0.052 : 0.025) * bump((z + axle) / 0.51) -
      0.178 * pow(clamp((z - nose + 0.49) / 0.49), 2.55) -
      0.142 * pow(clamp((rear + 0.44 - z) / 0.44), 2.6)
    );
  }
  function flank(z, t) {
    const waist = 0.775 - 0.058 * z;
    return (
      half(z) -
      0.076 * sq((t - 0.55) * 1.85) +
      0.022 * bump((t - waist) / 0.05) -
      0.049 * bump((t - 0.29 - 0.07 * z) / 0.125) * bump(z / 1.08) -
      0.014 * bump((t - 0.13) / 0.047)
    );
  }
  function endDepth(z, t, x) {
    const f = z > 0;
    return (
      (f ? 1 : -1) *
      ((f ? 0.179 : 0.14) * (1 - x * x) -
        0.069 * sq(2 * t - 1) +
        0.026 * bump((t - 0.44) / 0.145) -
        0.032 * smooth((t - 0.85) / 0.15))
    );
  }
  function edgeZ(z, t, x) {
    const a = smooth((z - nose + 0.44) / 0.44),
      b = smooth((rear + 0.44 - z) / 0.44);
    return z + a * endDepth(nose, t, x) + b * endDepth(rear, t, x);
  }
  function dome(x, z) {
    return (
      (1 - x * x) * (0.05 + 0.019 * bump(z / 1.5)) +
      0.022 * bump((abs(x) - 0.8) / 0.089) -
      0.016 * bump((abs(x) - 0.63) / 0.07) * smooth(z - 0.62)
    );
  }
  function deck(z, x) {
    return [x * flank(z, 1), shoulder(z) + dome(x, z), edgeZ(z, 1, x)];
  }
  function outer(s, z, t, out = 0) {
    return [s * (flank(z, t) + out), lerp(base, shoulder(z) + dome(1, z), t), edgeZ(z, t, 1)];
  }
  function face(z, x, t, d = 0) {
    return [x * flank(z, t), lerp(base, shoulder(z) + dome(x, z), t), edgeZ(z, t, x) + (z > 0 ? d : -d)];
  }
  grid(car, paint, 100, 44, (u, v) => deck(lerp(rear, nose, u), 2 * v - 1));
  for (const end of [nose, rear]) grid(car, paint, 48, 26, (u, v) => face(end, 2 * u - 1, v));
  box(car, black, 0, base + 0.031, -0.006, 1.28, 0.069, 4.27);
  // The roof is a continuous crowned surface. Its cross-section narrows at
  // the A and C pillars, with a distinct longitudinal profile for each car.
  const aft = sport ? -2.024 : suv ? -2.168 : -2.23,
    cowl = sport ? 0.912 : suv ? 1.197 : 1.084;
  const roofA = sport ? -0.206 : suv ? 0.468 : 0.093,
    roofB = sport ? -0.632 : suv ? -1.696 : -1.381;
  const windA = sport ? -0.073 : suv ? 0.595 : 0.221,
    windB = sport ? -0.89 : suv ? -1.773 : -1.47;
  function rise(z) {
    const u = clamp((cowl - z) / (cowl - roofA)),
      v = clamp((z - aft) / (roofB - aft));
    return (1 - pow(1 - u, sport ? 1.98 : 1.64)) * (1 - pow(1 - v, sport ? 2.08 : 1.64));
  }
  function roofPoint(z, x) {
    const h = rise(z),
      bend = 1 - x * x,
      h0 = shoulder(z) + 0.01;
    const width = half(z) - 0.091 - (sport ? 0.235 : suv ? 0.135 : 0.19) * h;
    const y = lerp(h0, crown - 0.048 - 0.02 * sq(z + 0.4), h);
    return [
      width * x,
      y + bend * (0.056 - 0.008 * h),
      z + bend * (0.151 * smooth(z - roofA + 0.18) - 0.112 * smooth(roofB - z + 0.23)),
    ];
  }
  function sideGlass(s, z, t, d = 0) {
    const top = roofPoint(z, 1),
      lower = outer(1, z, 1);
    return [
      s * (lerp(lower[0] - 0.009, top[0], t) + 0.023 * sin(t * PI) * rise(z) + d),
      lerp(lower[1] - 0.012, top[1], t),
      z,
    ];
  }
  for (const seg of [
    [aft, windB, glass],
    [windB, windA, suv ? black : paint],
    [windA, cowl, glass],
  ]) {
    grid(car, seg[2], 32, 24, (u, v) => roofPoint(lerp(seg[0], seg[1], u), 2 * v - 1));
  }
  const roof = grid(
    car,
    glass,
    24,
    20,
    (u, v) => {
      let p = roofPoint(lerp(roofB + 0.08, roofA - 0.018, u), (0.82 - 0.055 * sq(2 * u - 1)) * (2 * v - 1));
      p[1] += 0.006;
      return p;
    },
    'Moonroof',
  );
  motion(roof, 'WindowOpen_T', 'position[z]', 0, -0.35);
  const boot = group(car, 0, shoulder(aft), aft, 'Liftgate');
  grid(boot, paint, 24, 12, (u, v) => {
    let p = deck(lerp(rear, aft, v), 1.75 * u - 0.875);
    return [p[0], p[1] - shoulder(aft) + 0.01, p[2] - aft];
  });
  motion(boot, 'LuggageDoorOpen', 'rotation[x]', 0, 1.07);
  path(car, black, (u) => face(rear, 1.86 * u - 0.93, 0.815, 0.01), 0.035);
  path(car, red, (u) => face(rear, 1.86 * u - 0.93, 0.828, 0.047), 0.012);
  grid(car, trim, 28, 3, (u, v) => face(rear, 1.97 * u - 0.985, 0.017 + 0.166 * v, 0.014));
  grid(car, black, 24, 3, (u, v) => face(rear, 0.65 * u - 0.325, 0.38 + 0.17 * v, 0.015));
  // Use a curved waist and pressed sill with a small, constant panel gap.
  function skin(parent, s, a, b, overWheel) {
    grid(parent, paint, overWheel ? 48 : 28, 26, (u, v) => {
      const z = overWheel ? lerp(a, b, (1 - cos(u * PI)) * 0.5) : lerp(a, b, u);
      const y = overWheel ? R + sqrt(max(0, sq(arch) - sq(z - overWheel))) : base;
      return outer(s, z, lerp((y - base) / (shoulder(z) + dome(1, z) - base), 1, v));
    });
  }
  function wheelArch(s, z) {
    const lip = suv ? 0.063 : 0.031;
    function arc(u, delta, out) {
      const a = u * PI,
        zz = z + (arch + delta) * cos(a),
        y = R + (arch + delta) * sin(a);
      return outer(s, zz, (y - base) / (shoulder(zz) + dome(1, zz) - base), out);
    }
    grid(car, suv ? trim : paint, 64, 5, (u, v) => arc(u, (v - 0.13) * lip, 0.006 + 0.014 * sin(PI * v)));
    grid(car, black, 64, 2, (u, v) => arc(u, -0.003, -0.356 * v));
    grid(car, black, 48, 2, (u, v) => arc(u, -0.003 - 0.126 * v, -0.055));
    for (let i of [0, 1]) {
      grid(car, suv ? trim : paint, 5, 4, (u, v) => {
        const zz = z + (i ? -1 : 1) * (arch + lip * (u - 0.13));
        return outer(s, zz, ((R - base) * v) / (shoulder(zz) + dome(1, zz) - base), 0.006 + 0.014 * sin(PI * u));
      });
    }
    const liner = add(
      car,
      new T.CylinderGeometry(arch + 0.01, arch + 0.01, 0.035, 40),
      black,
      s * (W - 0.284),
      R,
      z,
    );
    liner.rotation.z = PI / 2;
    liner.scale.x = R / (arch + 0.01);
    grid(car, black, 2, 1, (u, v) => [s * (W - 0.151), lerp(base, R, v), z + (2 * u - 1) * arch]);
  }
  function wheel(s, z, id) {
    const carrier = group(car, s * (W - 0.105), R, z, 'Wheel_' + id);
    const roll = group(carrier, 0, 0, 0, 'Wheel_' + id + '_Roll_P');
    const rim = R * (sport ? 0.778 : suv ? 0.686 : 0.735);
    function radial(parent, mat, r, d, w) {
      const obj = add(parent, new T.CylinderGeometry(r, r, w, 48), mat, s * d, 0, 0);
      obj.rotation.z = PI / 2;
      return obj;
    }
    function lathe(mat, profile) {
      grid(roll, mat, 56, profile.length - 1, (u, v) => {
        const pair = profile[Math.round(v * (profile.length - 1))];
        return [s * pair[1], pair[0] * sin(2 * PI * u), pair[0] * cos(2 * PI * u)];
      });
    }
    lathe(rubber, [
      [rim, -0.105],
      [R - 0.03, -0.11],
      [R, -0.083],
      [R, 0.065],
      [R - 0.009, 0.095],
      [R - 0.021, 0.111],
      [rim + 0.03, 0.126],
      [rim + 0.012, 0.124],
      [rim, 0.117],
    ]);
    lathe(satin, [
      [rim, -0.108],
      [rim, 0.113],
      [rim - 0.007, 0.117],
      [rim - 0.011, 0.102],
      [rim - 0.011, 0.04],
    ]);
    lathe(chrome, [
      [rim - 0.003, 0.117],
      [rim + 0.002, 0.118],
      [rim + 0.004, 0.115],
    ]);
    radial(roll, black, rim, 0.021, 0.023);
    radial(roll, ceramic, rim * 0.788, 0.044, 0.018);
    radial(roll, trim, rim * 0.414, 0.055, 0.017);
    const caliper = box(carrier, sport ? red : satin, s * 0.066, 0, -rim * 0.59, 0.042, 0.184, 0.069);
    caliper.rotation.x = -0.2;
    const spokes = sport ? 5 : suv ? 5 : 12;
    // A cast spoke has a broad graphite web and a narrower diamond-cut edge.
    for (let i = 0; i < spokes; i++) {
      const a = (i * 2 * PI) / spokes;
      for (let branch of estate ? [1] : [-1, 1]) {
        function blade(u, v, d) {
          const r = lerp(0.039, rim - 0.006, u);
          const offset = branch * (suv ? 0.146 : sport ? 0.189 : 0.012) * smooth(u * 1.55 - 0.18);
          const theta =
            a +
            offset +
            u * (sport ? 0.097 : estate ? 0.16 : 0) +
            ((v - 0.5) * (suv ? 0.072 : estate ? 0.049 : 0.048)) / r;
          return [s * (0.089 + 0.028 * u - 0.011 * sin(PI * u) + d), r * sin(theta), r * cos(theta)];
        }
        grid(roll, satin, 8, 2, (u, v) => blade(u, v, 0));
        grid(roll, chrome, 8, 2, (u, v) => blade(u, 0.075 + 0.57 * v, 0.002 + 0.004 * sin(PI * v)));
        for (const side of [0, 1]) grid(roll, trim, 8, 1, (u, v) => blade(u, side, -0.027 * v));
      }
    }
    radial(roll, alloy, 0.064, 0.096, 0.032);
    radial(roll, black, 0.039, 0.116, 0.009);
    for (let i = 0; i < 5; i++) {
      const a = i * PI * 0.4;
      const bolt = radial(roll, chrome, 0.0065, 0.114, 0.009);
      bolt.position.y = 0.051 * cos(a);
      bolt.position.z = 0.051 * sin(a);
    }
    lathe(chrome, [
      [0.034, 0.122],
      [0.039, 0.122],
    ]);
  }
  // Each moving panel has a hinge at its leading edge. Coordinates remain
  // in vehicle space while closed so window trim meets both adjacent panes.
  for (let s of [-1, 1]) {
    const side = s > 0 ? 'L' : 'R',
      quarter = sport ? -1.51 : suv ? -1.897 : -2.009;
    skin(car, s, rear, -axle - arch);
    skin(car, s, -axle - arch, -edge, -axle);
    skin(car, s, edge, axle + arch, axle);
    skin(car, s, axle + arch, nose);
    for (let front of [true, false]) {
      const id = (front ? 'F' : 'B') + side,
        z = front ? axle : -axle;
      const a = front ? split : -edge,
        b = front ? edge : split;
      wheelArch(s, z);
      wheel(s, z, id);
      const door = group(car, s * (W - 0.059), 0, b, 'Door_' + id);
      const shell = group(door, -door.position.x, 0, -b);
      motion(door, 'DoorOpen_' + id, 'rotation[y]', 0, -s * 0.91);
      skin(shell, s, a, b);
      const part = group(shell, 0, 0, 0, 'Glass_' + id);
      motion(part, 'WindowOpen_' + id, 'scale[y]', 1, 0.63);
      grid(part, glass, 22, 7, (u, v) => sideGlass(s, lerp(a, b, u), v));
      path(shell, black, (v) => outer(s, a, 0.07 + 0.93 * v, 0.004), 0.004, 20);
      if (front || !sport) {
        let p = outer(s, a + 0.17, 0.797, 0.01);
        const handle = add(shell, new T.SphereGeometry(1, 14, 8), sport ? trim : chrome, ...p);
        handle.scale.set(0.018, 0.013, 0.094);
        handle.rotation.x = 0.047;
      }
      if (front) {
        path(
          shell,
          black,
          (u) => [s * (W - 0.08 + 0.186 * u), belt + 0.014 + 0.048 * u, b - 0.212 - 0.073 * u],
          0.028,
          7,
        );
        const cap = add(shell, new T.SphereGeometry(1, 18, 10), paint, s * (W + 0.086), belt + 0.096, b - 0.25);
        cap.scale.set(0.129, 0.061, 0.088);
        cap.rotation.y = -s * 0.35;
        const lower = add(shell, new T.SphereGeometry(1, 16, 8), black, s * (W + 0.086), belt + 0.073, b - 0.253);
        lower.scale.set(0.131, 0.045, 0.09);
        lower.rotation.y = -s * 0.35;
        path(
          shell,
          white,
          (u) => [s * (W + 0.05 + 0.135 * u), belt + 0.084, b - 0.165 - 0.046 * u],
          0.006,
          6,
          'Light_' + side + '_LOn_Door_F' + side,
        ).visible = false;
      }
    }
    grid(car, paint, 20, 6, (u, v) => sideGlass(s, lerp(aft, quarter, u), v));
    grid(car, glass, 16, 6, (u, v) => sideGlass(s, lerp(quarter, -edge, u), v));
    grid(car, paint, 12, 6, (u, v) => sideGlass(s, lerp(edge, cowl, u), v));
    for (let z of [split, -edge, quarter]) {
      grid(car, z === quarter ? paint : black, 6, 9, (u, v) => {
        let zz = z + 0.01 + (u - 0.5) * (z === quarter ? 0.115 : 0.081) - (z === quarter ? -0.082 : 0.028) * v;
        return sideGlass(s, zz, v, 0.004);
      });
    }
    const garnish = sport ? black : suv ? satin : chrome;
    if (suv) {
      grid(car, black, 27, 5, (u, v) => sideGlass(s, lerp(aft, quarter + 0.055, u), 0.028 + 0.944 * v, 0.008));
      grid(car, trim, 20, 5, (u, v) => outer(s, lerp(-edge, edge, u), 0.08 + 0.071 * v, 0.026));
    }
    path(car, suv ? black : paint, (u) => roofPoint(lerp(aft, cowl, u), s), 0.029, 57);
    path(car, garnish, (u) => sideGlass(s, lerp(quarter, edge, u), 0.965, 0.018), 0.012, 46);
    path(car, garnish, (u) => sideGlass(s, lerp(quarter, edge, u), 0.033, 0.009), 0.011, 40);
    path(car, black, (u) => deck(lerp(cowl, nose - 0.028, u), s * (0.752 + 0.11 * u)), 0.003, 28);
    if (!sport) {
      path(
        car,
        suv ? satin : chrome,
        (u) => {
          const p = roofPoint(lerp(roofB - 0.021, roofA + 0.014, u), s * 0.868);
          p[1] += 0.009 + 0.033 * sin(PI * u);
          return p;
        },
        suv ? 0.032 : 0.017,
      );
    }
    grid(car, trim, 32, 6, (u, v) => outer(s, lerp(-edge, edge, u), 0.005 + (suv ? 0.133 : 0.068) * v, 0.015));
    path(car, suv ? chrome : satin, (u) => outer(s, lerp(-edge, edge, u), 0.057 + 0.033 * u, 0.021), 0.009);
    grid(car, black, 20, 3, (u, v) => outer(s, rear + 0.412 * u, 0.751 + 0.131 * u + v * 0.114 * (1 - u), 0.012));
    path(car, red, (u) => outer(s, rear + 0.395 * u, 0.811 + 0.073 * u, 0.025), 0.018);
  }
  // Surface coordinates continue around each corner onto the fender.
  function fascia(s, u, t, d) {
    if (u <= 1) return face(nose, s * u, t, d);
    const p = outer(s, nose - 0.67 * (u - 1), t, d);
    p[2] += d * (1 - smooth((u - 1) * 6));
    return p;
  }
  function intake(u, v, d) {
    const x = 2 * u - 1;
    const taper = sport ? 0.647 - 0.21 * v : suv ? 0.63 + 0.031 * v : 0.52 + 0.215 * v;
    const h = sport ? 0.486 : suv ? 0.676 : 0.61;
    return face(nose, x * (taper - 0.038 * pow(abs(2 * v - 1), 5)), 0.092 + h * v + 0.024 * x * x, d);
  }
  grid(car, grille, 42, 19, (u, v) => intake(u, v, 0.012));
  for (let row = 1; row < (sport ? 6 : 8); row++) {
    const y = row / (sport ? 6 : 8);
    grid(car, suv ? alloy : trim, 32, 1, (u, v) => intake(0.022 + 0.956 * u, y + v * 0.021, 0.018));
  }
  if (!sport)
    for (let i = 1; i < 18; i++) {
      grid(car, suv ? satin : trim, 2, 15, (u, v) => intake(i / 18 + 0.005 * u, 0.025 + 0.95 * v, 0.019));
    }
  for (let k of [0, 1]) {
    path(car, estate ? chrome : satin, (u) => intake(u, k, 0.019), 0.009, 35);
    path(car, estate ? chrome : satin, (u) => intake(k, u, 0.019), 0.009, 17);
  }
  grid(car, black, 19, 4, (u, v) => face(nose, (2 * u - 1) * 0.319, 0.296 + 0.196 * v, 0.032));
  grid(car, trim, 39, 3, (u, v) => face(nose, (2 * u - 1) * 0.998, 0.01 + 0.068 * v, 0.031));
  path(car, chrome, (u) => face(nose, 0.216 * u - 0.108, 0.86 - 0.044 * sin(PI * u), 0.014), 0.009, 12);
  const lights = [],
    faces = [];
  for (let s of [-1, 1]) {
    function lamp(u, v, d) {
      const p = lerp(suv ? 0.6 : estate ? 0.45 : 0.363, 1.53, u);
      let t = (sport ? 0.798 : suv ? 0.818 : 0.788) + 0.114 * smooth(u);
      t += (v - 0.55) * (suv ? 0.17 : 0.151) * (0.14 + 0.86 * pow(sin(PI * u), 0.57));
      const xyz = fascia(s, p, t, d);
      const ref = shoulder(nose);
      xyz[1] = lerp(base, ref + 0.025, t) + 0.083 * u * u;
      xyz[2] += 0.003;
      return xyz;
    }
    grid(car, black, 42, 6, (u, v) => lamp(u, v, 0.012));
    path(car, satin, (u) => lamp(u, 0.03, 0.016), 0.005, 36);
    path(car, DRL, (u) => lamp(0.05 + 0.89 * u, 0.846, 0.019), 0.009, 36);
    if (suv) {
      grid(car, black, 16, 18, (u, v) => fascia(s, 0.858 + 0.198 * u, 0.31 + 0.58 * v, 0.009));
      path(car, DRL, (u) => fascia(s, 0.993, 0.375 + 0.505 * u, 0.016), 0.012, 15);
      for (let k = 0; k < 3; k++) {
        path(car, ceramic, (u) => fascia(s, 0.875 + 0.075 * u, 0.429 + 0.121 * k, 0.014), 0.012, 6);
      }
    }
    for (let k = 0; k < (sport ? 3 : 2); k++) {
      grid(car, alloy, 7, 2, (u, v) => lamp(0.209 + 0.096 * k + 0.067 * u, 0.19 + 0.427 * v, 0.021));
    }
    const l = lights.length / 3;
    for (let k = 0; k <= 32; k++) {
      for (let j = 0; j < 2; j++) lights.push(...lamp(0.063 + (0.87 * k) / 32, 0.68 + j * 0.214, 0.021));
      if (k) {
        let a = l + 2 * k;
        faces.push(a - 2, a - 1, a, a - 1, a + 1, a);
      }
    }
    path(
      car,
      white,
      (u) => lamp(0.19 + 0.359 * u, 0.446, 0.029),
      0.012,
      12,
      'Light_' + (s > 0 ? 'L' : 'R') + '_LOn_Ext',
    ).visible = false;
    if (!suv)
      grid(car, black, 20, 12, (u, v) =>
        fascia(s, lerp(0.747 + 0.05 * v, 0.996 + 0.11 * v, u), 0.139 + v * (0.335 + 0.183 * u), 0.013),
      );
    if (!suv)
      for (let k = 0; k < 3; k++)
        path(car, satin, (u) => fascia(s, 0.782 + 0.213 * u, 0.187 + 0.094 * k + 0.034 * u, 0.02), 0.008, 11);
    if (!suv)
      path(car, estate ? chrome : satin, (u) => fascia(s, 0.704 + 0.069 * u, 0.119 + 0.447 * u, 0.016), 0.014, 9);
  }
  mesh(car, white, lights, faces, 'Light_DRL_LOn_Ext');
  // Batch static surfaces only inside their own parent. Keep animated nodes,
  // wheel pivots and named lights independently addressable by the two viewers.
  function batch(parent) {
    const buckets = new Map();
    for (const obj of parent.children) {
      if (!obj.isMesh) {
        batch(obj);
        continue;
      }
      if (!/^(Part|CarPaint)_/.test(obj.name)) continue;
      if (!buckets.has(obj.material)) buckets.set(obj.material, []);
      buckets.get(obj.material).push(obj);
    }
    for (const [mat, items] of buckets) {
      if (items.length < 2) continue;
      const coords = [],
        normals = [],
        indices = [];
      for (const obj of items) {
        obj.updateMatrix();
        const g = obj.geometry.applyMatrix4(obj.matrix);
        const start = coords.length / 3;
        for (const x of g.attributes.position.array) coords.push(x);
        for (const x of g.attributes.normal.array) normals.push(x);
        if (g.index) {
          for (const x of g.index.array) indices.push(start + x);
        } else for (let i = 0; i < g.attributes.position.count; i++) indices.push(start + i);
        parent.remove(obj);
        g.dispose();
      }
      const g = new T.BufferGeometry();
      g.setAttribute('position', new T.Float32BufferAttribute(coords, 3));
      g.setAttribute('normal', new T.Float32BufferAttribute(normals, 3));
      g.setIndex(indices);
      add(parent, g, mat, 0, 0, 0);
    }
  }
  batch(car);
  // Uniform scale also preserves round tyres and aligned pressure anchors.
  car.scale.setScalar(suv ? 0.963 : 0.944);
  return { scene: car, model: car, paint: paint, animations: clips };
}
