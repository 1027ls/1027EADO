/* Local vehicle renderer. Model, textures, lighting and presentation effects stay on this device. */
(function () {
  'use strict';
  var route=/^#(home|preview)-(standard|sport|suv|estate)$/.exec(location.hash);
  var style=route?route[2]:'standard',home=!!route&&route[1]==='home';
  document.documentElement.classList.toggle('home',home);
  document.body.setAttribute('data-body',style);
  var disposed=false,active=false,frame=0,renderer,scene,camera,topCamera,car,shadow,ambient,keyLight,fillLight,resizeObserver;
  var frontAngle=style==='standard' ? .64 : .756;
  var azimuth=frontAngle,elevation=.13,radius=6.1,dragging=false,lastX=0,lastY=0,downX=0,downY=0;
  var paintMaterials=[],retiredMaterials=[],pendingPaint='#7B8784';
  var modelLoaded=false,contextLost=false,nightMode=false;
  var width=0,height=0,pixelRatio=0,shadowMap,wheelShadows=[];
  var topView=false,topWidth=2,topLength=4.6,orbitBeforeTop=null,dragMoved=false;
  var loading=document.getElementById('loading'),error=document.getElementById('error');
  var statusRow=document.getElementById('vehicle-status'),tireLayer=document.getElementById('tire-pressure');
  var lockLabel=document.getElementById('lock-state'),engineLabel=document.getElementById('engine-state'),stateNote=document.getElementById('state-note');
  var wheelKeys=['fl','fr','rl','rr'],wheelAnchors={},tireLabels={};
  var poseBindings=[['doors','fl','DoorOpen_FL'],['doors','fr','DoorOpen_FR'],['doors','rl','DoorOpen_BL'],['doors','rr','DoorOpen_BR'],['doors','trunk','LuggageDoorOpen'],
    ['windows','fl','WindowOpen_FL'],['windows','fr','WindowOpen_FR'],['windows','rl','WindowOpen_BL'],['windows','rr','WindowOpen_BR'],['windows','roof','WindowOpen_T']];
  var poseMixer,poseActions=[],poseValues=[],poseTargets=[],poseReported=[],poseTween=null,poseInitialized=false;
  var vehicleState=normalizeVehicleState(null),entryStarted=false,entryRunning=false,motionPreference=window.matchMedia?window.matchMedia('(prefers-reduced-motion: reduce)'):null;
  var vehicleSignature=JSON.stringify(vehicleState);
  var entryLights=[],entryLightMaterials=[],entryLightTimers=[],entryLightsRunning=false,entryLightGeneration=0,entryLightPulses=0,entryLightsCompiled=false;
  var entryWheels=[],entryWheelTween=null;
  var entryBeamGroup,entryBeamStarted=0,entryHeadlightBody,entryHeadlightMaterials=[];
  wheelKeys.forEach(function(key){tireLabels[key]=document.getElementById('tire-'+key);});
  function record(value){return value&&typeof value==='object'&&!Array.isArray(value)?value:{};}
  function nullableBoolean(value){return typeof value==='boolean'?value:null;}
  function nullableNumber(value,min,max){return typeof value==='number'&&isFinite(value)&&value>=min&&value<=max?value:null;}
  function normalizeVehicleState(raw){
    var value=record(raw),doors=record(value.doors),windows=record(value.windows),tires=record(value.tires);
    var result={reportedAt:typeof value.reportedAt==='string'?value.reportedAt.slice(0,64):'',stale:value.stale!==false,
      locked:nullableBoolean(value.locked),engineOn:nullableBoolean(value.engineOn),doors:{},windows:{},tires:{}};
    ['fl','fr','rl','rr','trunk'].forEach(function(key){result.doors[key]=nullableBoolean(doors[key]);});
    ['fl','fr','rl','rr','roof'].forEach(function(key){result.windows[key]=nullableNumber(windows[key],0,1);});
    wheelKeys.forEach(function(key){result.tires[key]=nullableNumber(tires[key],10,600);});
    return result;
  }
  function overlayVisibility(){
    var ready=modelLoaded&&document.body.getAttribute('data-state')==='ready';
    if(statusRow)statusRow.hidden=!ready;
    if(tireLayer)tireLayer.hidden=!ready||!topView;
  }
  function updateStateLabels(){
    var known=0;
    if(lockLabel){lockLabel.hidden=vehicleState.locked===null;lockLabel.textContent=vehicleState.locked===null?'':vehicleState.locked?'已锁车':'未锁车';}
    if(engineLabel){engineLabel.hidden=vehicleState.engineOn===null;engineLabel.textContent=vehicleState.engineOn===null?'':vehicleState.engineOn?'发动机运行':'发动机已熄火';}
    if(vehicleState.locked!==null)known++;if(vehicleState.engineOn!==null)known++;
    poseBindings.forEach(function(binding){if(vehicleState[binding[0]][binding[1]]!==null)known++;});
    wheelKeys.forEach(function(key){
      var value=vehicleState.tires[key],label=tireLabels[key];if(value!==null)known++;
      if(label){label.querySelector('strong').textContent=value===null?'--':String(Math.round(value*10)/10);label.classList.toggle('unknown',value===null);}
    });
    if(stateNote){
      stateNote.textContent=known===0?'车况未上报':vehicleState.stale?'上次上报 · 非实时':known<16?'部分车况未上报':'车辆上报';
      stateNote.title=vehicleState.reportedAt;
    }
    if(statusRow)statusRow.setAttribute('aria-label',[lockLabel&&!lockLabel.hidden?lockLabel.textContent:'',engineLabel&&!engineLabel.hidden?engineLabel.textContent:'',stateNote?stateNote.textContent:'',vehicleState.reportedAt].filter(Boolean).join('，'));
    document.body.setAttribute('data-vehicle-stale',String(vehicleState.stale));overlayVisibility();
  }
  function reducedMotion(){return !!(motionPreference&&motionPreference.matches);}
  function entryWheelAttributes(progress){
    document.body.setAttribute('data-entry-wheels',entryWheelTween?'running':'idle');
    document.body.setAttribute('data-entry-wheel-progress',String(progress));
  }
  function stopEntryWheels(suppressRender){
    var changed=!!entryWheelTween;entryWheelTween=null;
    entryWheels.forEach(function(wheel){wheel.node.quaternion.copy(wheel.bind);});
    entryWheelAttributes(0);if(changed&&!suppressRender)schedule();
  }
  function playEntryWheels(){
    if(entryWheelTween)return true;
    if(disposed||!active||document.hidden||contextLost||!modelLoaded||document.body.getAttribute('data-state')!=='ready'||!entryWheels.length||reducedMotion()){
      entryWheelAttributes(0);return false;
    }
    entryWheelTween={started:performance.now()};entryWheelAttributes(0);schedule();return true;
  }
  function stepEntryWheels(time){
    if(!entryWheelTween)return;
    var progress=Math.max(0,Math.min(1,(time-entryWheelTween.started)/1100));
    if(progress>=1){stopEntryWheels();return;}
    // Spin tyres and spokes together about each local axle (+X).
    var turn=new THREE.Quaternion().setFromAxisAngle(new THREE.Vector3(1,0,0),Math.PI*2*(1-Math.pow(1-progress,2.8)));
    entryWheels.forEach(function(wheel){wheel.node.quaternion.copy(wheel.bind).multiply(turn);});
    entryWheelAttributes(progress);
  }
  function configureEntryWheels(model){
    entryWheels=[];
    ['Wheel_FL','Wheel_FR','Wheel_BL','Wheel_BR'].forEach(function(name){
      var node=model.getObjectByName(name);if(node)entryWheels.push({node:node,bind:node.quaternion.clone()});
    });
    entryWheelAttributes(0);
  }
  function entryLightAttributes(phase){
    document.body.setAttribute('data-entry-lights',entryLightsRunning?'running':'idle');
    document.body.setAttribute('data-entry-light-phase',phase);
    document.body.setAttribute('data-entry-light-pulses',String(entryLightPulses));
  }
  function headlightAttributes(){
    var beam=0,ground=0,count=0;
    if(entryBeamGroup&&entryBeamGroup.visible)entryBeamGroup.children.forEach(function(node){
      if(!node.visible||node.material.opacity<=0)return;count++;
      if(node.userData.entryKind==='beam')beam=Math.max(beam,node.material.opacity);else ground=Math.max(ground,node.material.opacity);
    });
    document.body.setAttribute('data-entry-beams',count?'running':'idle');
    document.body.setAttribute('data-entry-beam-level',String(beam));
    document.body.setAttribute('data-entry-ground-level',String(ground));
    document.body.setAttribute('data-entry-beam-components',String(count));
  }
  function restoreHeadlights(){
    if(entryBeamGroup){entryBeamGroup.visible=false;entryBeamGroup.children.forEach(function(node){node.material.opacity=0;});}
    if(entryHeadlightBody){entryHeadlightBody.node.material=entryHeadlightBody.material;entryHeadlightBody.node.visible=entryHeadlightBody.visible;}
    headlightAttributes();
  }
  function stepHeadlights(time){
    if(!entryLightsRunning||!entryBeamGroup)return;
    var elapsed=Math.max(0,time-entryBeamStarted),level=Math.min(1,elapsed/90)*Math.max(0,Math.min(1,(1100-elapsed)/220));
    entryBeamGroup.visible=level>0;
    entryBeamGroup.children.forEach(function(node){node.material.opacity=node.userData.entryOpacity*level;});
    if(entryHeadlightBody){entryHeadlightBody.node.material=entryHeadlightBody.litMaterial;entryHeadlightBody.node.visible=true;}
    headlightAttributes();
  }
  function headlightTexture(ground){
    var canvas=document.createElement('canvas');canvas.width=64;canvas.height=128;
    var context=canvas.getContext('2d'),image=context.createImageData(canvas.width,canvas.height);
    for(var y=0;y<canvas.height;y++)for(var x=0;x<canvas.width;x++){
      var t=y/(canvas.height-1),u=(x/(canvas.width-1)-.5)*2,edge=Math.pow(Math.max(0,1-u*u),2);
      var length=ground?Math.pow(Math.sin(Math.PI*t),.7)*(1-.45*t):Math.min(1,t/.045)*Math.pow(1-t,1.25);
      var at=(y*canvas.width+x)*4,hot=edge*edge*(ground?.65:.8);
      image.data[at]=Math.round(244+11*hot);image.data[at+1]=Math.round(243+12*hot);image.data[at+2]=Math.round(236+19*hot);
      image.data[at+3]=Math.round(255*edge*length*(ground?.65:.48));
    }
    context.putImageData(image,0,0);var texture=new THREE.CanvasTexture(canvas);texture.flipY=false;texture.encoding=THREE.sRGBEncoding;return texture;
  }
  function headlightMaterial(texture){return new THREE.MeshBasicMaterial({map:texture,color:0xffffff,transparent:true,opacity:0,depthWrite:false,depthTest:true,side:THREE.DoubleSide,toneMapped:false});}
  function configureHeadlights(model){
    var lamp=model.getObjectByName('Light_DRL_LOn_Ext');if(!lamp||!lamp.material||!lamp.geometry)return;
    // Anchor on the actual LED vertices on each side, excluding the centre
    // grille strip and rearward wraparound, rather than a separate Icon marker.
    var points={fl:[],fr:[]},attribute=lamp.geometry.attributes.position,array=attribute.isInterleavedBufferAttribute?attribute.data.array:attribute.array;
    var divisor=attribute.normalized&&{Int8Array:127,Uint8Array:255,Int16Array:32767,Uint16Array:65535}[array.constructor.name];
    for(var i=0;i<attribute.count;i++){
      var point=new THREE.Vector3().fromBufferAttribute(attribute,i);
      if(divisor)point.set(Math.max(-1,point.x/divisor),Math.max(-1,point.y/divisor),Math.max(-1,point.z/divisor));
      point.applyMatrix4(lamp.matrixWorld);
      if(Math.abs(point.x)>topWidth*.22&&point.z>topLength/2-.45)points[point.x>0?'fl':'fr'].push(point);
    }
    if(!points.fl.length||!points.fr.length)return;
    var beamTexture=headlightTexture(false),groundTexture=headlightTexture(true);
    entryBeamGroup=new THREE.Group();entryBeamGroup.name='EntryHeadlights';entryBeamGroup.visible=false;car.add(entryBeamGroup);
    ['fl','fr'].forEach(function(key){
      var anchor=points[key].reduce(function(sum,point){return sum.add(point);},new THREE.Vector3()).multiplyScalar(1/points[key].length);
      var positions=[],uvs=[],indices=[],length=3.4,distances=[.015,.4,1.4,length],horizontalSlope=Math.tan(4*Math.PI/180);
      for(var plane=0;plane<3;plane++){
        var angle=plane*Math.PI/3;
        for(var segment=0;segment<distances.length-1;segment++){
          var offset=positions.length/3;
          // Three feathered sheets form a thin, level strip. Their centre
          // remains at the actual lamp height, with no downward scatter fan.
          for(var end=0;end<2;end++)for(var side=0;side<2;side++){
            var distance=distances[segment+end],spread=distance*horizontalSlope*(side?1:-1);
            positions.push(Math.cos(angle)*spread,Math.sin(angle)*spread*.08,distance);uvs.push(side,distance/length);
          }
          indices.push(offset,offset+2,offset+1,offset+1,offset+2,offset+3);
        }
      }
      var geometry=new THREE.BufferGeometry();geometry.setAttribute('position',new THREE.Float32BufferAttribute(positions,3));geometry.setAttribute('uv',new THREE.Float32BufferAttribute(uvs,2));geometry.setIndex(indices);
      var beam=new THREE.Mesh(geometry,headlightMaterial(beamTexture));beam.name='EntryHeadlightBeam_'+key;beam.position.copy(anchor);beam.userData.entryKind='beam';beam.userData.entryOpacity=.25;beam.renderOrder=3;entryBeamGroup.add(beam);
      var groundDistance=Math.max(.35,topLength/2+.025-anchor.z),near=anchor.z+groundDistance,far=anchor.z+length,nearWidth=groundDistance*horizontalSlope,farWidth=length*horizontalSlope,groundGeometry=new THREE.BufferGeometry();
      groundGeometry.setAttribute('position',new THREE.Float32BufferAttribute([anchor.x-nearWidth,.009,near,anchor.x+nearWidth,.009,near,anchor.x-farWidth,.009,far,anchor.x+farWidth,.009,far],3));
      groundGeometry.setAttribute('uv',new THREE.Float32BufferAttribute([0,0,1,0,0,1,1,1],2));groundGeometry.setIndex([0,2,1,1,2,3]);
      var spot=new THREE.Mesh(groundGeometry,headlightMaterial(groundTexture));spot.name='EntryHeadlightGround_'+key;spot.userData.entryKind='ground';spot.userData.entryOpacity=.25;spot.renderOrder=2;entryBeamGroup.add(spot);
    });
    var bases=Array.isArray(lamp.material)?lamp.material:[lamp.material],materials=bases.map(function(base){
      var material=cloneMaterial(base);color(material,'#FFFDF6');if(material.emissive)material.emissive.set('#FFFDF6').convertSRGBToLinear();material.emissiveIntensity=1.2;material.toneMapped=false;material.transparent=true;material.opacity=1;material.depthWrite=false;entryHeadlightMaterials.push(material);return material;
    });
    entryHeadlightBody={node:lamp,material:lamp.material,visible:lamp.visible,litMaterial:Array.isArray(lamp.material)?materials:materials[0]};
    entryBeamGroup.children.forEach(function(node){entryHeadlightMaterials.push(node.material);});headlightAttributes();
  }
  function restoreEntryLights(){
    entryLights.forEach(function(light){light.node.material=light.material;light.node.visible=light.visible;});
  }
  function stopEntryLights(suppressRender){
    var changed=entryLightsRunning;
    entryLightGeneration++;entryLightsRunning=false;
    entryLightTimers.forEach(function(timer){clearTimeout(timer);});entryLightTimers=[];
    restoreEntryLights();restoreHeadlights();entryLightAttributes('off');if(changed&&!suppressRender)schedule();
  }
  function showEntryLightPhase(on){
    if(on)entryLightPulses++;
    entryLights.forEach(function(light){light.node.material=on?light.litMaterial:light.material;light.node.visible=on?true:light.visible;});
    entryLightAttributes(on?'on':'off');schedule();
  }
  function playEntryLights(){
    if(entryLightsRunning)return true;
    entryLightPulses=0;
    if(disposed||!active||document.hidden||contextLost||!modelLoaded||document.body.getAttribute('data-state')!=='ready'||!entryLights.length||reducedMotion()){
      entryLightAttributes('off');return false;
    }
    entryLightsRunning=true;entryBeamStarted=performance.now();var generation=++entryLightGeneration;showEntryLightPhase(true);stepHeadlights(entryBeamStarted+1);
    [[330,false],[550,true],[880,false],[1100,null]].forEach(function(phase){
      entryLightTimers.push(setTimeout(function(){
        if(generation!==entryLightGeneration||!entryLightsRunning)return;
        if(disposed||!active||document.hidden||contextLost||reducedMotion()||phase[1]===null){stopEntryLights();return;}
        showEntryLightPhase(phase[1]);
      },phase[0]));
    });
    return true;
  }
  function configureEntryLights(model){
    entryLights=[];entryLightMaterials=[];entryLightsCompiled=false;
    ['RearSignal_L','RearSignal_R','Light_L_LOn_Ext','Light_R_LOn_Ext','Light_L_LOn_Door_FL','Light_R_LOn_Door_FR'].forEach(function(name){
      var node=model.getObjectByName(name);if(!node||!node.isMesh||!node.material)return;
      var originals=Array.isArray(node.material)?node.material:[node.material];
      var materials=originals.map(function(base){
        var material=cloneMaterial(base);color(material,'#FF800C');
        if(material.emissive)material.emissive.set('#FF6508').convertSRGBToLinear();
        material.emissiveIntensity=1.8;material.transparent=true;material.opacity=1;material.depthWrite=false;material.toneMapped=false;
        entryLightMaterials.push(material);return material;
      });
      entryLights.push({node:node,material:node.material,visible:node.visible,litMaterial:Array.isArray(node.material)?materials:materials[0]});
    });
    entryLightAttributes('off');
  }
  function prepareEntryLightPrograms(){
    if(entryLightsCompiled||entryLightsRunning||!entryLights.length||!renderer)return;
    try{
      entryLights.forEach(function(light){light.node.material=light.litMaterial;light.node.visible=true;});
      if(entryHeadlightBody){entryHeadlightBody.node.material=entryHeadlightBody.litMaterial;entryHeadlightBody.node.visible=true;}
      entryLightMaterials.concat(entryHeadlightMaterials).forEach(function(material){
        if(renderer.initTexture)[material.map,material.emissiveMap,material.normalMap,material.aoMap].forEach(function(texture){if(texture)renderer.initTexture(texture);});
      });
      // Warm the dedicated lamp programs before declaring the first model
      // frame ready, so shader compilation cannot consume the first pulse.
      renderer.compile(scene,camera);
    }catch(unsupported){/* Optional warm-up; a normal lamp draw still uses the renderer's own cache. */}
    finally{entryLightsCompiled=true;restoreEntryLights();restoreHeadlights();}
  }
  function settleEntry(){
    if(!entryRunning)return;
    entryRunning=false;document.body.classList.remove('entering');document.body.setAttribute('data-entry','settled');stopEntryLights();stopEntryWheels();
  }
  function entryEnded(event){if(event.target===renderer.domElement&&event.animationName==='vehicle-enter')settleEntry();}
  function startEntry(){
    if(entryStarted||!modelLoaded)return;
    entryStarted=true;
    if(reducedMotion()){document.body.setAttribute('data-entry','reduced');return;}
    entryRunning=true;document.body.setAttribute('data-entry','running');document.body.classList.add('entering');playEntryLights();playEntryWheels();
  }
  function useNativeEntry(){
    // The Android host waits for a committed WebGL frame before its one-shot compositor animation.
    settleEntry();entryStarted=true;document.body.setAttribute('data-entry','native');
  }
  function renderPose(values){
    if(!poseMixer)return;
    poseActions.forEach(function(binding,index){
      var action=binding.action;action.enabled=true;action.paused=true;action.time=values[index]*binding.duration;
    });
    poseMixer.update(0);
  }
  function settlePose(){
    if(!poseTween)return;poseTween=null;poseValues=poseTargets.slice();renderPose(poseValues);
  }
  function stepPose(time){
    if(!poseTween)return;
    var progress=Math.max(0,Math.min(1,(time-poseTween.started)/280)),ease=progress*progress*(3-2*progress);
    poseValues=poseTween.from.map(function(value,index){return value+(poseTargets[index]-value)*ease;});renderPose(poseValues);
    if(progress>=1)poseTween=null;
  }
  function applyVehiclePose(animate){
    if(!poseMixer)return;
    var next=poseActions.map(function(binding){var value=vehicleState[binding.group][binding.key];return value===null?null:typeof value==='boolean'?(value?1:0):value;});
    if(poseInitialized&&next.every(function(value,index){return value===poseReported[index];}))return;
    var canAnimate=animate&&poseInitialized&&active&&!document.hidden&&!dragging&&!reducedMotion(),changed=false,from=poseValues.slice();
    poseTargets=next.map(function(value){return value===null?0:value;});
    poseTargets.forEach(function(target,index){
      if(canAnimate&&poseReported[index]!==null&&next[index]!==null&&Math.abs(from[index]-target)>.0001)changed=true;
      else from[index]=target;
    });
    poseValues=from;poseReported=next;poseInitialized=true;
    poseTween=changed?{from:from.slice(),started:performance.now()}:null;renderPose(poseValues);
  }
  function configureStateAnimations(model,clips){
    poseMixer=new THREE.AnimationMixer(model);poseActions=[];poseInitialized=false;
    poseBindings.forEach(function(binding){
      var clip=THREE.AnimationClip.findByName(clips||[],binding[2]);if(!clip||!isFinite(clip.duration)||clip.duration<=0)return;
      var action=poseMixer.clipAction(clip);action.setLoop(THREE.LoopOnce,1);action.clampWhenFinished=true;action.play();action.paused=true;
      poseActions.push({group:binding[0],key:binding[1],action:action,duration:clip.duration});
    });
    poseValues=poseActions.map(function(){return 0;});poseReported=poseActions.map(function(){return null;});
    applyVehiclePose(false);
  }
  function setVehicleState(value){
    if(disposed)return;
    var next=normalizeVehicleState(value),signature=JSON.stringify(next);if(signature===vehicleSignature)return;
    vehicleState=next;vehicleSignature=signature;updateStateLabels();applyVehiclePose(true);schedule();
  }
  function motionChanged(){if(reducedMotion()){settleEntry();settlePose();stopEntryLights();stopEntryWheels();schedule();}}
  function setStatus(state,message){
    if(disposed)return;
    document.body.setAttribute('data-state',state);
    document.body.classList.toggle('ready',state==='ready');
    overlayVisibility();
    if(loading){loading.style.display=state==='loading'?'flex':'none';var text=loading.querySelector('span');if(text)text.textContent=message||'正在加载车辆';}
    if(error){error.style.display=state==='error'?'flex':'none';var label=error.querySelector('span');if(label)label.textContent=message||'车辆暂时无法加载';}
  }
  function failModel(message){
    if(disposed)return;
    // Restoring presentation state must not enqueue a draw that silently clears
    // the error. The user can explicitly retry the already loaded model.
    stopEntryLights(true);stopEntryWheels(true);settleEntry();settlePose();
    if(frame){cancelAnimationFrame(frame);frame=0;}
    setStatus('error',message||'车辆暂时无法加载');
    var retry=document.getElementById('retry');if(retry)retry.style.display=renderer&&!contextLost?'block':'none';
  }
  function disposeObject(root,extra){
    var geometries=new Set(),materials=new Set(extra||[]),textures=new Set();
    if(root)root.traverse(function(object){
      if(object.geometry)geometries.add(object.geometry);
      if(object.material)(Array.isArray(object.material)?object.material:[object.material]).forEach(function(m){if(m)materials.add(m);});
    });
    geometries.forEach(function(g){g.dispose();});
    materials.forEach(function(m){Object.keys(m).forEach(function(key){if(m[key]&&m[key].isTexture)textures.add(m[key]);});m.dispose();});
    textures.forEach(function(t){t.dispose();if(t.image&&typeof t.image.close==='function')t.image.close();});
  }
  function color(material,hex){material.color.set(hex).convertSRGBToLinear();}
  function applyPaint(){paintMaterials.forEach(function(m){color(m,pendingPaint);});}
  function cloneMaterial(base){return base.clone();}
  function createGround(){
    var canvas=document.createElement('canvas');canvas.width=128;canvas.height=128;
    var ctx=canvas.getContext('2d'),gradient=ctx.createRadialGradient(64,64,4,64,64,64);
    gradient.addColorStop(0,'rgba(255,255,255,.88)');gradient.addColorStop(.32,'rgba(255,255,255,.66)');
    gradient.addColorStop(.7,'rgba(255,255,255,.2)');gradient.addColorStop(1,'rgba(255,255,255,0)');
    ctx.fillStyle=gradient;ctx.fillRect(0,0,128,128);
    shadowMap=new THREE.CanvasTexture(canvas);
    shadow=new THREE.Mesh(new THREE.PlaneGeometry(1,1),new THREE.MeshBasicMaterial({color:0x121a20,map:shadowMap,transparent:true,opacity:.32,depthWrite:false,toneMapped:false}));
    shadow.name='VehicleGroundShadow';
    shadow.rotation.x=-Math.PI/2;shadow.position.y=.003;shadow.visible=false;scene.add(shadow);
  }
  function configureGround(model,size,scale){
    shadow.scale.set(size.x*scale*1.03,size.z*scale*.96,1);shadow.visible=true;
    model.updateMatrixWorld(true);wheelAnchors={};
    ['FL','FR','BL','BR'].forEach(function(code,i){
      wheelAnchors[wheelKeys[i]]=model.getObjectByName('Wheel_'+code).getWorldPosition(new THREE.Vector3());
    });
    wheelKeys.forEach(function(key){
      var point=wheelAnchors[key];if(!point)return;
      var contact=new THREE.Mesh(shadow.geometry,new THREE.MeshBasicMaterial({color:0x080d12,map:shadowMap,transparent:true,opacity:.42,depthWrite:false,toneMapped:false}));
      contact.name='WheelContactSoft_'+key;
      contact.rotation.x=-Math.PI/2;contact.position.set(point.x,.005,point.z);contact.scale.set(.44,.68,1);scene.add(contact);wheelShadows.push(contact);
      var core=new THREE.Mesh(shadow.geometry,new THREE.MeshBasicMaterial({color:0x080d12,map:shadowMap,transparent:true,opacity:.64,depthWrite:false,toneMapped:false}));
      core.name='WheelContactCore_'+key;core.userData.contactCore=true;
      core.rotation.x=-Math.PI/2;core.position.set(point.x,.006,point.z);core.scale.set(.25,.29,1);scene.add(core);wheelShadows.push(core);
    });
    updateLighting();
  }
  function positionTireLabels(){
    overlayVisibility();if(!topView||!tireLayer||tireLayer.hidden)return;
    wheelKeys.forEach(function(key){
      var label=tireLabels[key],anchor=wheelAnchors[key];if(!label||!anchor)return;
      var point=anchor.clone().project(topCamera),x=(point.x+1)*width/2,y=(1-point.y)*height/2;
      var labelWidth=label.offsetWidth,labelHeight=label.offsetHeight,left=key==='fl'||key==='rl';
      var horizontal=left?x-labelWidth-14:x+14;
      label.style.left=Math.max(4,Math.min(width-labelWidth-4,horizontal)).toFixed(1)+'px';
      label.style.top=Math.max(29,Math.min(height-labelHeight-23,y-labelHeight/2)).toFixed(1)+'px';
    });
  }
  function updateLighting(){
    if(!ambient)return;
    ambient.intensity=nightMode?.46:.62;keyLight.intensity=nightMode?.75:1.05;fillLight.intensity=nightMode?.32:.4;
    if(shadow)shadow.material.opacity=nightMode?.4:.32;
    wheelShadows.forEach(function(m){m.material.opacity=m.userData.contactCore?(nightMode?.72:.64):(nightMode?.55:.48);});
  }
  function buildVehicle(){
    var sedan=style==='standard'?makeEadoSedan(THREE):makeTouringBody(THREE,style),model=sedan.model;
    car.add(model);car.updateMatrixWorld(true);
    var size=new THREE.Box3().setFromObject(model).getSize(new THREE.Vector3());
    topWidth=size.x;topLength=size.z;
    configureGround(model,size,1);configureStateAnimations(model,sedan.animations);
    configureEntryLights(model);configureEntryWheels(model);configureHeadlights(model);
    paintMaterials=[sedan.paint];retiredMaterials=entryLightMaterials.concat(entryHeadlightMaterials);
    modelLoaded=true;applyPaint();
    document.body.setAttribute('data-model',style==='standard'?'sedan':style);
    document.getElementById('hint').textContent='拖动旋转 · 点按俯视';updateStateLabels();schedule();
  }
  function schedule(){if(!disposed&&active&&!document.hidden&&!contextLost&&document.body.getAttribute('data-state')!=='error'&&!frame)frame=requestAnimationFrame(draw);}
  function draw(){
    frame=0;if(disposed||!active||document.hidden||contextLost||!renderer||document.body.getAttribute('data-state')==='error')return;
    var now=performance.now();stepPose(now);stepEntryWheels(now);stepHeadlights(now);
    prepareEntryLightPrograms();
    var w=Math.max(1,document.documentElement.clientWidth),h=Math.max(1,document.documentElement.clientHeight);
    var ratio=Math.min(window.devicePixelRatio||1,dragging||entryWheelTween||entryLightsRunning?2:3,Math.sqrt(1300000/(w*h)));
    if(w!==width||h!==height||Math.abs(ratio-pixelRatio)>.01){width=w;height=h;pixelRatio=ratio;renderer.setPixelRatio(ratio);renderer.setSize(w,h,false);camera.aspect=w/h;camera.updateProjectionMatrix();}
    var fit=radius*Math.max(home?.88:1,1.49/camera.aspect),viewCamera=camera;
    if(topView){
      // The sedan's nose is +Z. A separate vertical camera keeps it pointing up,
      // with a fitted orthographic frame instead of a diagonal elevated view.
      var halfHeight=Math.max(topLength/2,topWidth/(2*camera.aspect))*1.12;
      topCamera.left=-halfHeight*camera.aspect;topCamera.right=halfHeight*camera.aspect;
      topCamera.top=halfHeight;topCamera.bottom=-halfHeight;topCamera.updateProjectionMatrix();
      topCamera.position.set(0,10,0);topCamera.up.set(0,0,1);topCamera.lookAt(0,0,0);viewCamera=topCamera;
    }else{
      camera.up.set(0,1,0);
      camera.position.set(Math.cos(azimuth)*Math.cos(elevation)*fit,.7+Math.sin(elevation)*fit,Math.sin(azimuth)*Math.cos(elevation)*fit);
      camera.lookAt(0,.7,0);
    }
    try{
      renderer.setRenderTarget(null);renderer.render(scene,viewCamera);
      if(modelLoaded&&document.body.getAttribute('data-state')!=='ready')setStatus('ready');
      if(modelLoaded){startEntry();positionTireLabels();}
      if(poseTween||entryWheelTween||entryLightsRunning&&entryBeamGroup)schedule();
    }
    catch(unavailable){failModel('此设备暂不能显示车辆预览');}
  }
  function down(event){if(!active||!modelLoaded||dragging)return;settleEntry();settlePose();stopEntryLights();stopEntryWheels();dragging=true;dragMoved=false;downX=lastX=event.clientX;downY=lastY=event.clientY;try{renderer.domElement.setPointerCapture(event.pointerId);}catch(ignore){}event.preventDefault();schedule();}
  function move(event){
    if(!dragging||!active)return;
    if(!dragMoved&&Math.hypot(event.clientX-downX,event.clientY-downY)<6){event.preventDefault();return;}
    dragMoved=true;
    if(topView){
      topView=false;azimuth=-Math.PI/2;elevation=Math.PI/2-.01;
      radius=Math.max(topLength/2,topWidth/(2*camera.aspect))*1.12/Math.tan(camera.fov*Math.PI/360)/(width/height<1.2?1.2:1);
    }
    // Move the visible surface with the finger, rather than orbiting in the opposite direction.
    azimuth+=(event.clientX-lastX)*.008;
    elevation=Math.max(.08,Math.min(Math.PI/2-.01,elevation+(event.clientY-lastY)*.006));
    lastX=event.clientX;lastY=event.clientY;document.body.setAttribute('data-view','manual');event.preventDefault();schedule();
  }
  function up(event){
    var wasDragging=dragging;dragging=false;
    if(wasDragging&&!dragMoved&&event&&event.type==='pointerup'&&Math.hypot(event.clientX-downX,event.clientY-downY)<6){
      if(topView&&orbitBeforeTop){
        topView=false;azimuth=orbitBeforeTop.azimuth;elevation=orbitBeforeTop.elevation;radius=orbitBeforeTop.radius;
        document.body.setAttribute('data-view',orbitBeforeTop.view);
      }else setView(topView?'front':'top');
    }
    schedule();
  }
  function setActive(value){active=!!value&&!disposed;if(!active){dragging=false;settleEntry();settlePose();stopEntryLights();stopEntryWheels();if(frame){cancelAnimationFrame(frame);frame=0;}}else schedule();}
  function setState(hex,night,visible,backdrop){
    if(disposed)return;nightMode=!!night;document.body.classList.toggle('night',nightMode);document.documentElement.classList.toggle('custom-backdrop',!!backdrop);
    if(/^#[0-9a-f]{6}$/i.test(hex)){pendingPaint=hex;applyPaint();}updateLighting();setActive(visible);schedule();
  }
  function visibilityChanged(){
    if(document.hidden){dragging=false;settleEntry();settlePose();stopEntryLights();stopEntryWheels();if(frame){cancelAnimationFrame(frame);frame=0;}}
    else schedule();
  }
  function lost(event){event.preventDefault();contextLost=true;entryLightsCompiled=false;settleEntry();settlePose();stopEntryLights();stopEntryWheels();if(frame){cancelAnimationFrame(frame);frame=0;}setStatus('loading','车辆预览恢复中');}
  function restored(){
    contextLost=false;pixelRatio=0;
    if(modelLoaded)schedule();
    else failModel('车辆加载未完成，请重试');
  }
  function retry(){
    if(disposed||contextLost||!renderer)return;
    if(modelLoaded){
      try{renderer.setRenderTarget(null);renderer.resetState();}catch(ignored){}
      setStatus('loading','正在恢复车辆预览');schedule();
    }

  }
  function setView(preset){
    if(disposed)return;
    settleEntry();settlePose();
    if(preset==='front'){topView=false;azimuth=frontAngle;elevation=.13;radius=6.1;}
    else if(preset==='side'){topView=false;azimuth=.05;elevation=.13;radius=6.1;}
    else if(preset==='top'){
      if(!topView)orbitBeforeTop={azimuth:azimuth,elevation:elevation,radius:radius,view:document.body.getAttribute('data-view')||'front'};
      topView=true;
    }
    else return;
    dragging=false;document.body.setAttribute('data-view',preset);schedule();
  }
  function resetView(){setView('front');}
  function dispose(){
    if(disposed)return;setActive(false);disposed=true;
    if(resizeObserver)resizeObserver.disconnect();window.removeEventListener('resize',schedule);document.removeEventListener('visibilitychange',visibilityChanged);
    if(motionPreference){if(motionPreference.removeEventListener)motionPreference.removeEventListener('change',motionChanged);else if(motionPreference.removeListener)motionPreference.removeListener(motionChanged);}
    var retryButton=document.getElementById('retry');if(retryButton)retryButton.removeEventListener('click',retry);
    if(poseMixer){poseMixer.stopAllAction();poseMixer.uncacheRoot(poseMixer.getRoot());poseMixer=null;}
    if(renderer){var canvas=renderer.domElement;canvas.removeEventListener('animationend',entryEnded);canvas.removeEventListener('pointerdown',down);canvas.removeEventListener('pointermove',move);canvas.removeEventListener('pointerup',up);canvas.removeEventListener('pointercancel',up);canvas.removeEventListener('webglcontextlost',lost);canvas.removeEventListener('webglcontextrestored',restored);disposeObject(scene,retiredMaterials);renderer.dispose();renderer.forceContextLoss();}
  }
  window.vehiclePreview={setState:setState,setVehicleState:setVehicleState,setActive:setActive,dispose:dispose,retry:retry,setView:setView,resetView:resetView,useNativeEntry:useNativeEntry,playEntryLights:playEntryLights,stopEntryLights:stopEntryLights,playEntryWheels:playEntryWheels,stopEntryWheels:stopEntryWheels};
  try{
    renderer=new THREE.WebGLRenderer({alpha:true,antialias:true,powerPreference:'low-power'});renderer.setClearColor(0,0);
    renderer.outputEncoding=THREE.sRGBEncoding;renderer.toneMapping=THREE.ACESFilmicToneMapping;renderer.toneMappingExposure=.98;
    document.body.insertBefore(renderer.domElement,document.body.firstChild);scene=new THREE.Scene();camera=new THREE.PerspectiveCamera(35,1,.1,40);topCamera=new THREE.OrthographicCamera(-1,1,1,-1,.1,40);car=new THREE.Group();scene.add(car);
    ambient=new THREE.HemisphereLight(0xf3f6fc,0x82705d,.62);scene.add(ambient);
    keyLight=new THREE.DirectionalLight(0xfff4e2,1.05);keyLight.position.set(-4,6,5);scene.add(keyLight);
    fillLight=new THREE.DirectionalLight(0xe1eaff,.4);fillLight.position.set(4,3,-4);scene.add(fillLight);
    createGround();buildVehicle();
    var canvas=renderer.domElement;canvas.addEventListener('animationend',entryEnded);canvas.addEventListener('pointerdown',down,{passive:false});canvas.addEventListener('pointermove',move,{passive:false});canvas.addEventListener('pointerup',up);canvas.addEventListener('pointercancel',up);canvas.addEventListener('webglcontextlost',lost);canvas.addEventListener('webglcontextrestored',restored);
    var retryButton=document.getElementById('retry');if(retryButton)retryButton.addEventListener('click',retry);
    window.addEventListener('resize',schedule);document.addEventListener('visibilitychange',visibilityChanged);
    if(motionPreference){if(motionPreference.addEventListener)motionPreference.addEventListener('change',motionChanged);else if(motionPreference.addListener)motionPreference.addListener(motionChanged);}
    updateStateLabels();
    entryLightAttributes('off');entryWheelAttributes(0);headlightAttributes();
    if(window.ResizeObserver){resizeObserver=new ResizeObserver(schedule);resizeObserver.observe(document.documentElement);}
  }catch(unavailable){failModel('此设备暂不能显示车辆预览');if(renderer){renderer.dispose();renderer=null;}var retryButton=document.getElementById('retry');if(retryButton)retryButton.style.display='none';}
})();
