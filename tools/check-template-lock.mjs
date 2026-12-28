// Validate the resource bytes without depending on the ZIP compressor version.
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';

const assets = new URL('../apps/app/src/main/assets/', import.meta.url);
const pin = JSON.parse(readFileSync(new URL('on-demand/apk-template.json', assets), 'utf8'));
const apk = readFileSync(new URL('template.apk', assets));
const sha = createHash('sha256').update(apk).digest('hex');
if (pin.id !== 'apk-template' || pin.resource !== 'assets/template.apk' ||
    apk.length !== pin.resourceBytes || sha !== pin.resourceSha256) {
    throw new Error('template.apk 与组件锁不一致，请使用 build-resource-components.py 生成新版本并同步发布。');
}
console.log('apk-template', pin.version, sha);
