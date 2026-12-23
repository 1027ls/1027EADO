/* Original 1027EADO bodies. Metres, +Z forward. The door panels, wheels and
   glass are separate parts. Only the chosen vehicle is built. */
function makeTouringBody(T, kind) {
  'use strict';
  var suv=kind==='suv', sport=kind==='sport', estate=kind==='estate';
  if(!suv && !sport && !estate) throw new Error('Unknown vehicle style');
  var car=new T.Group(), clips=[], index=0;
  var belt=suv?1.065:sport ? .874:.951, height=suv?1.738:sport?1.326:1.483;
  var W=suv ? .968:sport ? .933:.908, R=suv ? .39:sport ? .342:.353;
  var base=suv ? .285:.178, rear=estate?-2.42:suv?-2.26:-2.295;
  var nose=2.29, axle=suv?1.398:1.368, arch=R+.054;
  var roofFront=suv ? .501:sport ? .164:.354, roofRear=suv?-1.55:sport?-.778:-1.787;
  var tail=sport?-1.84:rear+.157, front=suv?1.178:1.114;
  function finish(c,metal,rough) {
    var m=new T.MeshStandardMaterial({color:c,metalness:metal,roughness:rough,side:T.DoubleSide});
    if (Number(T.REVISION)<152) m.color.convertSRGBToLinear();
    return m;
  }
  var paint=finish(0x73868e,.32,.29), chrome=finish(0xcbd4d9,.65,.245);
  var trim=finish(0x21292f,.26,.44), rubber=finish(0x191b20,.02,.76);
  var black=finish(0x101923,.13,.31), glass=finish(0x213242,.56,.20), alloy=finish(0x626c77,.6,.36);
  var red=finish(0xcc1625,.33,.22), white=finish(0xe0f7ff,.23,.14);
  red.emissive.setHex(0x660009); white.emissive.setHex(0x526679);
  function add(parent,shape,mat,x,y,z,name) {
    var object=shape?new T.Mesh(shape,mat):new T.Group();
    object.position.set(x,y,z);
    object.name=name||(mat===paint?'CarPaint_':'Part_')+(++index);
    parent.add(object);return object;
  }
  function box(parent,mat,x,y,z,w,h,d,name) {
    return add(parent,new T.BoxGeometry(w,h,d),mat,x,y,z,name);
  }
  function group(parent,x,y,z,name){return add(parent,null,null,x,y,z,name);}
  function motion(group,clip,property,a,b) {
    clips.push(new T.AnimationClip(clip,1,[new T.NumberKeyframeTrack(group.name+'.'+property,[0,.5,1],[a,(a+b)/2,b])]));
  }
  function mesh(parent,mat,vertices,faces,name) {
    var g=new T.BufferGeometry();
    g.setAttribute('position',new T.Float32BufferAttribute(vertices,3));
    g.setIndex(faces);g.computeVertexNormals();
    return add(parent,g,mat,0,0,0,name);
  }
  function grid(parent,mat,n,m,point,name) {
    var v=[],f=[];
    for(var i=0;i<=n;i++)for(var j=0;j<=m;j++){
      var p=point(i/n,j/m);v.push(p[0],p[1],p[2]);
      if(i<n && j<m){var a=i*(m+1)+j,b=a+m+1;f.push(a,b,b+1,a,b+1,a+1);}
    }
    return mesh(parent,mat,v,f,name);
  }
  function rod(parent,mat,a,b,r) {
    var u=new T.Vector3().fromArray(a),d=new T.Vector3().fromArray(b).sub(u);
    var c=u.clone().addScaledVector(d,.5),obj=add(parent,new T.CylinderGeometry(r,r,d.length(),8),mat,c.x,c.y,c.z);
    obj.quaternion.setFromUnitVectors(new T.Vector3(0,1,0),d.normalize());
    return obj;
  }
  function mix(x,y,t){return x+(y-x)*t;}
  function sq(t){return t*t;}
  function archY(z) {
    var offset=Math.abs(Math.abs(z)-axle);
    return offset<arch ? R+Math.sqrt(Math.max(0,arch*arch-offset*offset)) : base;
  }
  function width(z){
    return W-.185*sq(Math.max(0,1-(nose-z)/.51))-.126*sq(Math.max(0,1-(z-rear)/.44))
          +.023*Math.exp(-sq((Math.abs(z)-axle)/.41));
  }
  function shoulder(z){
    return belt-.038*z-.10*sq(Math.max(0,z-1.23))+.016*Math.exp(-sq((z-axle)/.42));
  }
  function sideX(y,z){
    var t=(y-base)/(shoulder(z)-base);
    return width(z)-.047*sq((t-.52)*2)+.022*Math.exp(-sq((t-.775)/.075))
         -.043*Math.exp(-sq((t-.25)/.14))*Math.max(0,1-z*z);
  }
  function hoop(parent,z0,z1,pivot,sign,steps){
    grid(parent,paint,steps,15,function(u,v){
      var z=mix(z0,z1,u),y=mix(archY(z),shoulder(z),v);
      return [sign*sideX(y,z),y,z-pivot];
    });
  }
  // Bonnet and shoulders with twin pressed character lines.
  grid(car,paint,40,34,function(u,v) {
    var z=mix(rear,nose,u),x=2*v-1;
    return [x*sideX(shoulder(z),z),shoulder(z)+.06*(1-x*x)+.018*Math.exp(-sq((Math.abs(x)-.72)/.083)),z];
  });
  [rear,nose].forEach(function(z){
    grid(car,paint,28,15,function(u,v) {
      var x=2*u-1,y=mix(base,shoulder(z),v);
      return [x*sideX(y,z),y+v*(.06*(1-x*x)+.018*Math.exp(-sq((Math.abs(x)-.72)/.083))),z];
    });
  });
  box(car,trim,0,base+.01,(nose+rear)/2,W*1.35,.065,nose-rear-.04);
  // Frameless glasshouse, tapered A pillars and a long D pillar on the estate.
  function cabinX(t){return W-.071-(sport ? .23:suv ? .138:.158)*t;}
  function glassPoint(z,t,s){return [s*cabinX(t),mix(shoulder(z),height-.047,t),z];}
  function crossGlass(end,top){
    grid(car,glass,12,24,function(u,v){
      var z=mix(end,top,u),x=2*v-1;
      return [x*cabinX(u),mix(shoulder(z),height-.047,u)+(.065-.038*u)*(1-x*x),z];
    });
  }
  crossGlass(front,roofFront);crossGlass(tail,roofRear);
  grid(car,paint,12,20,function(u,v){
    var x=2*v-1;
    return [x*cabinX(1),height-.047+.027*(1-x*x)+.021*Math.sin(Math.PI*u),mix(roofRear,roofFront,u)];
  });
  var roof=grid(car,glass,12,20,function(u,v){
    var x=1.68*v-.84,t=.23+.54*u;
    return [x*cabinX(1),height-.042+.027*(1-x*x)+.021*Math.sin(Math.PI*t),mix(roofRear,roofFront,t)];
  },'Moonroof');
  motion(roof,'WindowOpen_T','position[z]',roof.position.z,roof.position.z-.35);
  var boot=group(car,0,shoulder(tail)+.05,tail,'Liftgate');
  box(boot,paint,0,-.014,(rear-tail)/2,W*1.52,.075,tail-rear);
  box(boot,red,0,-.136,rear-tail-.02,W*1.65,sport ? .021:.041,.046);
  motion(boot,'LuggageDoorOpen','rotation[x]',0,1.07);
  var lights=[],faces=[];
  [-1,1].forEach(function(s){
    var side=s>0?'L':'R',gap=.005,edge=axle-arch-.006,split=sport?-.258:-.069;
    hoop(car,rear,-axle-arch,0,s,12);hoop(car,-axle-arch,-edge,0,s,64);
    hoop(car,edge,axle+arch,0,s,64);hoop(car,axle+arch,nose,0,s,14);
    box(car,trim,s*(W-.027),base+.024,0,.069,suv ? .129:.072,2*edge+.006);
    box(car,sport?red:chrome,s*(W+.01),base+.045,0,.014,.014,2*edge-.075);
    rod(car,paint,glassPoint(front,0,s),glassPoint(roofFront,1,s),.034);
    rod(car,paint,glassPoint(tail,0,s),glassPoint(roofRear,1,s),sport ? .047:.062);
    rod(car,paint,glassPoint(roofFront,1,s),glassPoint(roofRear,1,s),.035);
    if(!sport){
      rod(car,suv?trim:chrome,[s*.58,height+.056,roofRear+.11],[s*.58,height+.056,roofFront-.09],.023);
      [roofRear+.16,roofFront-.14].forEach(function(z){box(car,trim,s*.58,height+.018,z,.052,.081,.16);});
    }
    function pane(parent,pivot,a,b,c,d,material) {
      grid(parent,material,10,6,function(u,v){
        var z=mix(mix(a,b,u),mix(c,d,u),v),p=glassPoint(z,v,s);
        p[2]-=pivot;return p;
      });
    }
    pane(car,0,tail,-edge-gap,roofRear,sport?-.645:-edge-gap,glass);
    pane(car,0,edge,front,sport ? .092:roofFront-.08,roofFront,glass);
    [false,true].forEach(function(f){
      var id=(f?'F':'B')+side,a=f?split+gap:-edge+gap,b=f?edge-gap:split-gap;
      var c=f?split-.019:sport?-.645:-edge+gap,d=f?(sport ? .092:roofFront-.08):split-.088;
      var door=group(car,s*(W-.078),0,b,'Door_'+id);
      var shell=group(door,-s*(W-.078),0,0);
      hoop(shell,a,b,b,s,12);motion(door,'DoorOpen_'+id,'rotation[y]',0,-s*.91);
      var windowPart=group(shell,0,0,0,'Glass_'+id);
      pane(windowPart,b,a,b,c,d,glass);
      motion(windowPart,'WindowOpen_'+id,'scale[y]',1,.63);
      rod(shell,chrome,[s*cabinX(0),shoulder(a),a-b],[s*cabinX(0),shoulder(b),0],.012);
      rod(shell,black,[s*cabinX(0),shoulder(a),a-b],[s*cabinX(1),height-.047,c-b],.021);
      if(f || !sport)box(shell,chrome,s*(W+.003),shoulder(a)-.122,a-b+.145,.032,.022,.171);
      if(f){
        var mirror=add(shell,new T.SphereGeometry(.103,16,9),paint,s*(W+.064),belt+.071,-.116);
        mirror.scale.set(1.42,.62,.78);
        box(shell,black,s*(W+.074),belt+.08,-.184,.194,.071,.015);
        box(shell,white,s*(W+.071),belt+.071,-.041,.171,.011,.011,'Light_'+side+'_LOn_Door_F'+side).visible=false;
      }
      var z=f?axle:-axle;
      grid(car,suv?trim:paint,44,3,function(u,v){
        var theta=u*Math.PI,rr=arch-.012+v*(suv ? .064:.036);
        return [s*(W+.022+.009*Math.sin(Math.PI*v)),R+rr*Math.sin(theta),z+rr*Math.cos(theta)];
      });
      var wheel=group(car,s*(W-.09),R,z,'Wheel_'+id);
      var roll=group(wheel,0,0,0,'Wheel_'+id+'_Roll_P');
      var tyre=add(roll,new T.CylinderGeometry(R,R,.206,48),rubber,0,0,0);
      tyre.rotation.z=Math.PI/2;
      function ring(mat,rad,depth,thickness) {
        var obj=add(roll,new T.TorusGeometry(rad,thickness,8,40),mat,s*depth,0,0);
        obj.rotation.y=Math.PI/2;
      }
      var rim=R*(suv ? .67:sport ? .778:.732);
      ring(rubber,(R+rim)/2,.087,(R-rim)*.50); ring(chrome,rim,.114,.012);
      var disk=add(roll,new T.CylinderGeometry(rim*.95,rim*.95,.011,32),trim,s*.105,0,0);
      disk.rotation.z=Math.PI/2;
      var count=suv?6:sport?10:8;
      for(var i=0;i<count;i++) {
        var t=i*Math.PI*2/count,offset=sport ? .17:.058;
        rod(roll,chrome,[s*.139,.04*Math.sin(t),.04*Math.cos(t)],[s*.121,rim*Math.sin(t+offset),rim*Math.cos(t+offset)],suv ? .025:.014);
        if(!sport)rod(roll,alloy,[s*.13,.12*Math.sin(t),.12*Math.cos(t)],[s*.119,rim*Math.sin(t-.14),rim*Math.cos(t-.14)],.013);
      }
      var hub=add(roll,new T.CylinderGeometry(.06,.06,.031,20),alloy,s*.137,0,0);
      hub.rotation.z=Math.PI/2;ring(chrome,.042,.153,.006);
    });
    var lampH=shoulder(nose)-.055;
    grid(car,black,10,2,function(u,v){
      return [s*(.231+u*.568),lampH+.075*u+v*.076,nose+.008-.208*u*u*u];
    });
    var l=lights.length/3;
    for(var k=0;k<=10;k++){
      var u=k/10;
      for(var j=0;j<2;j++)lights.push(s*(.26+u*.53),lampH+.04+.075*u+j*.023,nose+.013-.205*u*u*u);
      if(k){var start=l+2*k;faces.push(start-2,start-1,start,start-1,start+1,start);}
    }
    box(car,white,s*.493,lampH+.072,nose+.017,.379,.017,.014,'Light_'+side+'_LOn_Ext').visible=false;
    box(car,black,s*.62,base+.143,nose+.004,.133,.191,.051);
    box(car,white,s*.62,base+.166,nose+.032,.018,.129,.011);
    box(car,red,s*.623,shoulder(rear)-.142,rear-.021,.25,.079,.036);
    box(car,chrome,s*.583,base+.053,rear-.018,.19,.045,.057);
  });
  mesh(car,white,lights,faces,'Light_DRL_LOn_Ext');
  var h=suv ? .489:sport ? .26:.352;
  // A shaped intake follows the bumper. Each style has a different taper.
  function grille(u,v,offset) {
    var x=(u*2-1)*(suv ? .52-.03*sq(v*2-1):sport ? .545-.15*v:.432+.086*v);
    return [x,base+.05+h*v+.019*sq(x),nose+.025+.026*Math.sin(v*Math.PI)-.035*sq(x)+offset];
  }
  grid(car,black,24,8,function(u,v){return grille(u,v,0);});
  for(var slat=1;slat<(suv?7:5);slat++){
    grid(car,suv?alloy:trim,16,1,function(u,v){
      return grille(.035+.93*u,slat/(suv?7:5)+v*.033,.006);
    });
  }
  grid(car,trim,26,3,function(u,v){
    var x=u*2-1;
    return [x*.748,base+.026+.018*sq(x)+.037*v,nose+.079-.072*sq(x)];
  });
  box(car,chrome,0,base+h+.032,nose+.057,.111,.023,.02);
  return {scene:car,model:car,paint:paint,animations:clips};
}
