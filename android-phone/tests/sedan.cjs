'use strict';
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const folder = path.join(__dirname, '../assets/vehicle');
const source = name => fs.readFileSync(path.join(folder, name), 'utf8');
const T = require(path.join(folder, 'three.min.js'));
const sedan = vm.runInNewContext(source('sedan.js') + '\nmakeEadoSedan')(T);
const model = sedan.model;
assert(sedan.paint.isMaterial);
const size = new T.Box3().setFromObject(model).getSize(new T.Vector3());
assert(size.z > 4 && size.z < 5 && size.y > 1 && size.y < 2 && size.x > 1.7 && size.x < 2.5);
for (const key of ['FL','FR','BL','BR']) {
  const wheel = model.getObjectByName('Wheel_' + key);
  assert.equal(wheel.position.x > 0, key[1] === 'L');
  assert.equal(wheel.position.z > 0, key[0] === 'F');
}
const mixer = new T.AnimationMixer(model);
assert.equal(sedan.animations.length,10);
const actions = sedan.animations.map(clip => {
  const action = mixer.clipAction(clip);
  action.setLoop(T.LoopOnce,1); action.clampWhenFinished=true;
  action.play(); action.paused=true; action.time=1; return action;
});
mixer.update(0);
for (const key of ['FL','FR','BL','BR']) {
  assert(Math.abs(model.getObjectByName('Hinge_'+key).rotation.y) > .9);
  assert(model.getObjectByName('Pane_'+key).scale.y < .7);
}
assert(model.getObjectByName('Boot').rotation.x > 1);
assert(model.getObjectByName('Moonroof').position.z < -.5);
actions.forEach(a => { a.time=0; });
mixer.update(0);
assert.equal(model.getObjectByName('Hinge_FL').rotation.y,0);
assert.equal(model.getObjectByName('Pane_FR').scale.y,1);
assert.equal(model.getObjectByName('Boot').rotation.x,0);
assert(!/XMLHttpRequest|\.glb\b|\.hdr\b|cube\//.test(source('viewer.js')));
console.log('Sedan dimensions, four tyre anchors, ten open/close animations and local rendering passed');

require('./bodies.cjs');
