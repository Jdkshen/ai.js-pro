#!/usr/bin/env node
// Optional offline signing step, run AFTER build-components-manifest.mjs.
// No network, no key generation, no changes to input or existing output.
import { readFileSync, writeFileSync } from 'node:fs';
import { createPrivateKey, createPublicKey, sign, verify } from 'node:crypto';
import { pathToFileURL } from 'node:url';

function name(s) {
    if (typeof s !== 'string' || !/^[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}$/.test(s)
        || s.includes('..') || s === 'active') throw Error('Invalid release identifier');
    return s;
}
function number(n, min = 1) {
    if (!Number.isInteger(n) || n < min || n > 2147483647) throw Error('Invalid release number');
    return n;
}
export function canonical(row) {
    if (!Array.isArray(row.dependencies) || row.dependencies.length > 32) throw Error('Invalid dependencies');
    if (typeof row.sha256 !== 'string' || !/^[a-f0-9]{64}$/.test(row.sha256)) throw Error('Invalid sha256');
    const fields = [
        'AIJS-COMPONENT-RSA-SHA256-V1',
        name(row.publisher), name(row.keyId), name(row.id), name(row.version),
        number(row.versionCode), row.abi === '' ? '' : name(row.abi),
        number(row.minAppVersion, 0), number(row.dataSchema), number(row.sizeBytes), row.sha256
    ];
    const ranges = new Map();
    for (const dep of row.dependencies) {
        const id = name(dep.id);
        if (id === row.id || ranges.has(id) || number(dep.minCode) > number(dep.maxCode)) {
            throw Error('Invalid dependency ' + id);
        }
        ranges.set(id, [id,dep.minCode,dep.maxCode].join(':'));
    }
    for (const id of [...ranges.keys()].sort()) fields.push(ranges.get(id));
    return Buffer.from(fields.join('\n') + '\n', 'utf8');
}
export function signCatalog(catalog, policy, key) {
    if (catalog.schema !== 1 || !Array.isArray(catalog.components)) throw Error('Expected a schema 1 catalog');
    if (key.asymmetricKeyType !== 'rsa' || key.asymmetricKeyDetails.modulusLength < 2048 ||
        key.asymmetricKeyDetails.modulusLength > 8192) throw Error('Expected RSA 2048–8192');
    const publicKey = createPublicKey(key);
    const spki = publicKey.export({format:'der', type:'spki'}).toString('hex');
    if (spki !== policy.publicKeyHex) throw Error('Key does not match the pinned public key');
    if (!Array.isArray(policy.releases) || !policy.releases.length) throw Error('Empty signing list');
    const components = catalog.components.slice();
    const signed = new Set();
    for (const r of policy.releases) {
        const indices = components.map((item,i) => (item.id === r.id && item.version === r.version
            && item.sha256 === r.sha256) ? i : -1).filter(i => i !== -1);
        if (indices.length !== 1 || signed.has(indices[0])) throw Error('Ambiguous or missing pinned release ' + r.id);
        const i = indices[0];
        signed.add(i);
        if (r.id === 'apk-template' || r.id === 'yolo-sample') throw Error('Host-pinned assets are not catalog releases');
        const row = { ...components[i], publisher:policy.publisher, keyId:policy.keyId,
            dataSchema:r.dataSchema, dependencies:r.dependencies };
        const bytes = canonical(row);
        const signature = sign('RSA-SHA256', bytes, key);
        if (!verify('RSA-SHA256', bytes, publicKey, signature)) throw Error('Self verification failed');
        components[i] = {...row, signature:signature.toString('hex')};
    }
    return {...catalog,components};
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    const [src, spec, dest] = process.argv.slice(2);
    if (!dest || process.argv.length !== 5 || !process.env.AIJS_COMPONENT_SIGNING_KEY) {
        throw Error('Set AIJS_COMPONENT_SIGNING_KEY to an offline PEM path, pass catalog.json policy.json NEW.json');
    }
    const json = f => JSON.parse(readFileSync(f,'utf8').replace(/^\uFEFF/,''));
    const output = signCatalog(json(src),json(spec),createPrivateKey(readFileSync(process.env.AIJS_COMPONENT_SIGNING_KEY)));
    writeFileSync(dest, JSON.stringify(output, null, 2) + '\n', {flag:'wx'});
}
