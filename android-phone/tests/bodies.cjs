'use strict';
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const folder = path.join(__dirname, '../assets/vehicle');
const source = name => fs.readFileSync(path.join(folder, name), 'utf8');
const T = require(path.join(folder, 'three.min.js'));
const create = vm.runInNewContext(source('bodies.js') + '\nmakeTouringBody');
assert.throws(() => create(T, 'other'));
const sizes = {};
for (const style of ['sport', 'suv', 'estate']) {
  const {model, paint, animations} = create(T, style);
  const part = name => model.getObjectByName(name);
  let meshes = 0;
  model.traverse(node => {
    if (!node.isMesh) return;
    meshes++;
    const geometry = node.geometry;
    for (const attribute of ['position', 'normal']) {
      assert(geometry.attributes[attribute].array.every(Number.isFinite));
    }
    assert(geometry.index.array.every(i => i < geometry.attributes.position.count));
  });
  assert(meshes < 90, 'batch static details without merging animated nodes');
  assert(part('Light_DRL_LOn_Ext').geometry.attributes.position.count >= 64);
  const size = sizes[style] = new T.Box3().setFromObject(model).getSize(new T.Vector3());
  assert(size.z > 4 && size.z < 5 && size.y > 1 && size.y < 2 && size.x > 1.7 && size.x < 2.5);
  assert.equal(animations.length, 10);
  const mixer = new T.AnimationMixer(model);
  const actions = animations.map(clip => {
    const action = mixer.clipAction(clip);
    action.setLoop(T.LoopOnce, 1);
    action.clampWhenFinished = true;
    action.play();
    action.paused = true;
    action.time = 1;
    return action;
  });
  mixer.update(0);
  for (const id of ['FL', 'FR', 'BL', 'BR']) {
    const wheel = part('Wheel_' + id);
    assert.equal(wheel.position.x > 0, id[1] === 'L');
    assert.equal(wheel.position.z > 0, id[0] === 'F');
    assert(part('Wheel_' + id + '_Roll_P'));
    assert(Math.abs(part('Door_' + id).rotation.y) > .9);
    assert(part('Glass_' + id).scale.y < .7);
  }
  assert(part('Liftgate').rotation.x > 1 && part('Moonroof').position.z < -.3);
  actions.forEach(a => { a.time = 0; });
  mixer.update(0);
  assert.equal(part('Door_FL').rotation.y, 0);
  assert.equal(part('Glass_FR').scale.y, 1);
  assert.equal(part('Liftgate').rotation.x, 0);
  assert.equal(part('Moonroof').position.z, 0);
  assert(paint.isMaterial && part('Light_DRL_LOn_Ext'));
}
assert(sizes.sport.y < sizes.estate.y && sizes.estate.y < sizes.suv.y);
assert(sizes.estate.z > sizes.suv.z);
console.log('Three vehicle bodies, wheel geometry and opening animations passed');
