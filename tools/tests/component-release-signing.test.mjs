import {test} from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync, verify } from 'node:crypto';
import { canonical, signCatalog } from '../components/sign-release.mjs';

const {privateKey, publicKey} = generateKeyPairSync('rsa', {modulusLength:2048});
const sha256 = 'a'.repeat(64);
const archive = {id:'widget',version:'1.0',sha256,versionCode:1,minAppVersion:0,abi:'',url:'./one.zip',sizeBytes:88};
const catalog = {schema:1, components:[archive]};
const policy = {publisher:'owner',keyId:'k1',publicKeyHex:publicKey.export({format:'der',type:'spki'}).toString('hex'),
    releases:[{id:archive.id,version:archive.version,sha256,dataSchema:1,
        dependencies:[{id:'z',minCode:2,maxCode:3},{id:'A',minCode:1,maxCode:2}]}]};
test('catalog binds payload and dependency ranges, not mirror names', () => {
    const row = signCatalog(catalog,policy,privateKey).components[0];
    const bytes = canonical({...row,url:'./two.zip'});
    assert.equal(bytes.toString(), 'AIJS-COMPONENT-RSA-SHA256-V1\nowner\nk1\nwidget\n1.0\n1\n\n0\n1\n88\n'+sha256+'\nA:1:2\nz:2:3\n');
    const signature = Buffer.from(row.signature,'hex');
    assert.ok(verify('RSA-SHA256',bytes,publicKey,signature));
    assert.equal(verify('RSA-SHA256',canonical({...row,versionCode:2}),publicKey,signature),false);
    assert.equal(archive.signature,undefined);
});
test('refuse unknown keys, digest mismatch, duplicate rows and invalid ranges', () => {
    assert.throws(() => signCatalog(catalog,{...policy,publicKeyHex:'ab'},privateKey),/pinned public key/);
    assert.throws(() => signCatalog({...catalog,components:[{...archive,sha256:'1'.repeat(64)}]},policy,privateKey),/missing/);
    assert.throws(() => signCatalog({...catalog,components:[archive,archive]},policy,privateKey),/Ambiguous/);
    const row = signCatalog(catalog,policy,privateKey).components[0];
    assert.throws(() => canonical({...row,dependencies:[{id:'a',minCode:3,maxCode:1}]}),/dependency/);
});
