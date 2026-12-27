// 公開ページの index.html と sw.js を www に写し、アプリのときだけ Capacitor の土台を読み込むようにする
import { mkdirSync, copyFileSync, readFileSync, writeFileSync } from 'node:fs';
mkdirSync('www', { recursive: true });
copyFileSync('../sw.js', 'www/sw.js');
copyFileSync('node_modules/@capacitor/core/dist/capacitor.js', 'www/capacitor.js');
let html = readFileSync('../index.html', 'utf8');
html = html.replace('<head>', '<head>\n<script src="capacitor.js"></script>');
writeFileSync('www/index.html', html);
console.log('www を用意した');
