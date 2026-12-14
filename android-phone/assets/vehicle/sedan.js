/* 1027EADO public edition. An original parametric sedan in metres.
   Forward is +Z, driver's side +X, height +Y. No remote or model files. */
function makeEadoSedan(T) {
  'use strict';
  var car = new T.Group(), clips = [];
  function finish(hex, shine) {
    var m = new T.MeshPhongMaterial({side:T.DoubleSide, shininess:shine || 25});
    m.color.setHex(hex).convertSRGBToLinear();
    return m;
  }
  var enamel = finish(0x718480,85), chrome = finish(0xc9d6db,95);
  var tyre = finish(0x182029), trim = finish(0x25323c), glass = finish(0x42617a,105);
  var red = finish(0xcd303c), ice = finish(0xd6f5ff), hidden = finish(0x11161d);
  function piece(parent, geo, material, x,y,z, name) {
    var node = geo ? new T.Mesh(geo, material) : new T.Group();
    node.position.set(x,y,z); node.name=name || ''; parent.add(node);
    return node;
  }
  function block(parent, material, x,y,z, w,h,d, name) {
    return piece(parent,new T.BoxGeometry(w,h,d),material,x,y,z,name);
  }
  function surface(parent, material, vertices, indices, name) {
    var geo=new T.BufferGeometry();
    geo.setAttribute('position',new T.Float32BufferAttribute(vertices,3));
    geo.setIndex(indices); geo.computeVertexNormals();
    return piece(parent,geo,material,0,0,0,name);
  }
  function quad(parent, mat, a,b,c,d) {
    return surface(parent,mat,a.concat(b,c,d),[0,1,2,0,2,3]);
  }
  function line(parent, mat, a,b,r) {
    var start=new T.Vector3().fromArray(a), end=new T.Vector3().fromArray(b);
    var mid=start.clone().lerp(end,.5);
    var rod=piece(parent,new T.CylinderGeometry(r,r,start.distanceTo(end),8),mat,mid.x,mid.y,mid.z);
    rod.quaternion.setFromUnitVectors(new T.Vector3(0,1,0),end.sub(start).normalize());
  }
  function track(name, node, property, from, to) {
    clips.push(new T.AnimationClip(name,1,[new T.NumberKeyframeTrack(node.name+'.'+property,[0,1],[from,to])]));
  }
  // Ring stations describe the tail, rear haunch, shoulder line and tapered nose.
  var skin=[], faces=[];
  [[-2.28,.63,.73],[-2.19,.809,.897],[-1.88,.87,.95],[-1.33,.88,.984],
   [-.98,.836,.971],[.82,.836,.919],[1.38,.883,.885],[1.93,.85,.84],
   [2.18,.792,.779],[2.29,.633,.661]].forEach(function(s,i) {
    var z=s[0], w=s[1], y=s[2];
    var ring=[[0,y+.034],[w*.84,y],[w,.8*y],[w,.404],[w*.91,.224],
      [-w*.91,.224],[-w,.404],[-w,.8*y],[-w*.84,y]];
    ring.forEach(function(p,j) {
      skin.push(p[0],p[1],z);
      if(!i)return;
      var a=(i-1)*9+j,b=(i-1)*9+(j+1)%9;
      faces.push(a,a+9,b,b,a+9,b+9);
    });
  });
  for(var i=1;i<8;i++)faces.push(0,i,i+1,81,82+i,81+i);
  surface(car,enamel,skin,faces);
  // Curved glasshouse, two windshield planes and a sliding roof panel.
  quad(car,glass,[-.752,.951,1.1],[.752,.951,1.1],[.638,1.436,.34],[-.638,1.436,.34]);
  quad(car,glass,[.75,1,-1.64],[-.75,1,-1.64],[-.624,1.415,-.78],[.624,1.415,-.78]);
  block(car,trim,0,1.434,-.22,1.28,.038,1.13);
  block(car,enamel,0,1.46,-.535,1.29,.036,.545);
  var roof=block(car,glass,0,1.487,.004,1.043,.021,.528,'Moonroof');
  track('WindowOpen_T',roof,'position[z]',.004,-.536);
  var boot=piece(car,null,null,0,.995,-1.634,'Boot');
  block(boot,enamel,0,-.026,-.306,1.45,.052,.6).rotation.x=-.09;
  block(boot,red,0,-.067,-.59,1.525,.033,.048);
  track('LuggageDoorOpen',boot,'rotation[x]',0,1.05);
  block(car,trim,0,.427,2.288,1.244,.338,.039);
  for(i=0;i<5;i++)block(car,chrome,0,.312+i*.052,2.31,1.08+i*.03,.008,.012);
  block(car,chrome,0,.589,2.318,.141,.05,.022);
  block(car,trim,0,.499,-2.286,.61,.129,.024);
  block(car,trim,0,.245,-2.255,1.32,.112,.067);
  var ledVertices=[],ledFaces=[];
  [1,-1].forEach(function(sign) {
    var side=sign>0?'L':'R';
    block(car,enamel,sign*.592,1.46,.038,.125,.041,.603);
    block(car,enamel,sign*.847,.229,-.067,.064,.108,2.115);
    line(car,enamel,[sign*.77,.93,1.11],[sign*.63,1.44,.326],.034);
    line(car,enamel,[sign*.63,1.44,.326],[sign*.625,1.433,-.78],.039);
    line(car,enamel,[sign*.625,1.433,-.78],[sign*.788,.952,-1.635],.046);
    line(car,trim,[sign*.825,.945,-.11],[sign*.636,1.449,-.249],.039);
    quad(car,enamel,[sign*.87,.94,-1.634],[sign*.843,.97,-1.003],
      [sign*.629,1.416,-.73],[sign*.63,1.419,-.827]);
    block(car,red,sign*.603,.734,-2.258,.407,.102,.065).rotation.y=-sign*.315;
    var lens=block(car,ice,sign*.592,.689,2.219,.399,.086,.096);
    lens.rotation.y=sign*.31;
    var start=ledVertices.length/3;
    ledVertices.push(sign*.415,.675,2.331,sign*.8,.693,2.21,sign*.8,.74,2.21,sign*.415,.721,2.331);
    ledFaces.push(start,start+1,start+2,start,start+2,start+3);
    block(car,hidden,sign*.725,.636,2.22,.16,.039,.078,'Light_'+side+'_LOn_Ext').visible=false;
    block(car,hidden,sign*.655,.74,-2.301,.281,.036,.038,'RearSignal_'+side).visible=false;

    [true,false].forEach(function(front) {
      var id=(front?'F':'B')+side, pivot=front?.902:-.122;
      var door=piece(car,null,null,sign*.83,0,pivot,'Hinge_'+id);
      track('DoorOpen_'+id,door,'rotation[y]',0,-sign*.99);
      var length=front?1:.86;
      block(door,enamel,0,.612,-length/2,.079,.656,length-.014);
      line(door,chrome,[sign*.043,.928,-length],[sign*.043,.928,0],.011);
      block(door,chrome,sign*.046,.846,-length+.17,.048,.025,.162);
      var panel=piece(door,null,null,0,0,0,'Pane_'+id);
      var back=front?-1.101:-.694, tip=front?-.567:-.139;
      quad(panel,glass,[0,.934,0],[0,.934,-length],[-sign*.196,1.437,back],[-sign*.196,1.437,tip]);
      track('WindowOpen_'+id,panel,'scale[y]',1,.61);
      if(front){
        block(door,enamel,sign*.124,1.005,-.055,.226,.085,.139);
        block(door,hidden,sign*.132,1.009,.021,.174,.022,.02,'Light_'+side+'_LOn_Door_F'+side).visible=false;
      }
      var wheel=piece(car,null,null,sign*.863,.346,front?1.394:-1.385,'Wheel_'+id);
      var rubber=piece(wheel,new T.CylinderGeometry(.346,.346,.209,36),tyre,0,0,0);
      rubber.rotation.z=Math.PI/2;
      var rim=piece(wheel,new T.TorusGeometry(.244,.017,8,32),chrome,sign*.108,0,0);
      rim.rotation.y=Math.PI/2;
      var hub=piece(wheel,new T.CylinderGeometry(.076,.076,.039,16),trim,sign*.13,0,0);
      hub.rotation.z=Math.PI/2;
      for(var spoke=0;spoke<5;spoke++) {
        var angle=spoke*2*Math.PI/5;
        block(wheel,chrome,sign*.115,.144*Math.cos(angle),.144*Math.sin(angle),.026,.192,.04).rotation.x=angle;
      }
    });
  });
  surface(car,hidden,ledVertices,ledFaces,'Light_DRL_LOn_Ext').visible=false;
  return {model:car,animations:clips,paint:enamel};
}
