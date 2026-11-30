const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const path = require('node:path');
const { test } = require('node:test');
const vm = require('node:vm');

const window = {};
const script = readFileSync(path.join(__dirname, '../web/viewer-interaction.js'), 'utf8');
const config = {
  root: 'root', initial: 'root', models: { root: {
    id: 'unzen', modern: true, model: { Moc: 'unzen.moc3', Textures: ['unzen.png'] },
    controllers: { LipSync: { Enabled: true, Gain: 5, Items: [{ Id: 'ParamMouthOpenY' }] } },
    nativeOptions: { Groups: [{ Target: 'Parameter', Name: 'LipSync', Ids: ['ParamMouthOpenY2'] }] },
    resources: {}, groups: {},
  } },
};
vm.runInNewContext(script, {
  window, URL, location: { href: 'https://example.invalid/' },
  fetch: async () => ({ ok: true, json: async () => config }),
});
const interaction = window.viewerInteraction;

test('the packed Android player binds its controller and Cubism to the declared source ID', async () => {
  const graph = await interaction.load('viewer.json');
  const packed = await graph.prepare('root');
  assert.equal(packed.metadata.pageMouthIds.join(), 'ParamMouthOpenY2');
  assert.equal(packed.metadata.Groups.find(row => row.Name === 'LipSync').Ids.join(), 'ParamMouthOpenY2');
  assert.equal(packed.lipSyncProfile.items.map(row => row.Id).join(), 'ParamMouthOpenY2');
});

test('the raw role profile keeps matching controller settings and falls back for legacy roles', () => {
  const groups = config.models.root.nativeOptions.Groups;
  const item = { Parameter: 'ParamMouthOpenY2', Weight: .4, Enabled: false };
  const profile = interaction.resolveLipSync({ Items: [item] }, groups);
  assert.equal(profile.items[0], item);
  assert.equal(profile.ids.length, 0);
  assert.equal(profile.motionIds.join(), 'ParamMouthOpenY2');
  assert.equal(interaction.resolveLipSync({ items: [{ id: 'PARAM_MOUTH_OPEN_Y' }] }, []).ids.join(), 'PARAM_MOUTH_OPEN_Y');
});
