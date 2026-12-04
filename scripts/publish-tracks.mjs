#!/usr/bin/env node
// Публикует www/tracks.json и треки из www/tracks в S3-совместимое хранилище,
// которое создаёт ExtraOrbital. Так обновления трасс выходят без новой сборки APK:
//
//   npx extraorbital provision . --source freebuff
//   npm run tracks:publish
//
// Ключи читаются только из окружения (R2_*), в репозитории их нет.

import { createReadStream } from 'node:fs';
import { readdir, stat } from 'node:fs/promises';
import { join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

import { PutObjectCommand, S3Client } from '@aws-sdk/client-s3';

const root = fileURLToPath(new URL('..', import.meta.url));

const CONTENT_TYPES = {
  '.json': 'application/json; charset=utf-8',
  '.gpx': 'application/gpx+xml; charset=utf-8',
  '.png': 'image/png',
  '.webp': 'image/webp',
};

function required(name) {
  const value = process.env[name];
  if (!value) {
    console.error(`Не задана переменная окружения ${name}. Запустите: npx extraorbital provision .`);
    process.exit(1);
  }
  return value;
}

const bucket = required('R2_BUCKET');
const client = new S3Client({
  // R2 адресует бакет как путь на хосте аккаунта, а не как поддомен,
  // поэтому без forcePathStyle SDK ничего не находит.
  region: 'auto',
  endpoint: required('R2_ENDPOINT'),
  forcePathStyle: true,
  credentials: {
    accessKeyId: required('R2_ACCESS_KEY_ID'),
    secretAccessKey: required('R2_SECRET_ACCESS_KEY'),
  },
});

async function* walk(dir) {
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) yield* walk(path);
    else if (entry.isFile()) yield path;
  }
}

const www = join(root, 'www');
const files = [join(www, 'tracks.json')];
for await (const file of walk(join(www, 'tracks'))) files.push(file);

for (const file of files) {
  const key = relative(www, file).split(sep).join('/');
  const { size } = await stat(file);
  await client.send(new PutObjectCommand({
    Bucket: bucket,
    Key: key,
    Body: createReadStream(file),
    ContentLength: size,
    ContentType: CONTENT_TYPES[key.slice(key.lastIndexOf('.'))] ?? 'application/octet-stream',
  }));
  console.log(`✓ ${key} (${size} Б)`);
}

console.log(`Готово: ${files.length} файл(ов) → ${bucket}`);
