/* 零依赖静态服务器：node server.js ，自动打开浏览器 */
const http = require('http');
const fs = require('fs');
const path = require('path');
const { exec } = require('child_process');

const ROOT = __dirname;
const PORT_START = 8765;
const PORT_END = 8780;

const MIME = {
    '.html': 'text/html; charset=utf-8',
    '.js': 'text/javascript; charset=utf-8',
    '.css': 'text/css; charset=utf-8',
    '.json': 'application/json; charset=utf-8',
    '.png': 'image/png',
    '.jpg': 'image/jpeg',
    '.svg': 'image/svg+xml',
    '.ico': 'image/x-icon'
};

const server = http.createServer((req, res) => {
    let urlPath = decodeURIComponent(req.url.split('?')[0]);
    if (urlPath === '/') urlPath = '/index.html';

    const filePath = path.normalize(path.join(ROOT, urlPath));
    if (!filePath.startsWith(ROOT)) {
        res.writeHead(403);
        res.end('403 Forbidden');
        return;
    }

    fs.readFile(filePath, (err, data) => {
        if (err) {
            res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
            res.end('404 Not Found: ' + urlPath);
            return;
        }
        const ext = path.extname(filePath).toLowerCase();
        res.writeHead(200, { 'Content-Type': MIME[ext] || 'application/octet-stream' });
        res.end(data);
    });
});

function listen(port) {
    server.once('error', (err) => {
        if (err.code === 'EADDRINUSE' && port < PORT_END) {
            listen(port + 1);
        } else {
            console.error('启动失败：', err.message);
            process.exit(1);
        }
    });
    server.listen(port, () => {
        const url = `http://localhost:${port}/`;
        console.log('==========================================');
        console.log('  省市区抽签已启动：' + url);
        console.log('  按 Ctrl+C 停止服务');
        console.log('==========================================');
        if (process.env.OPEN_BROWSER !== '0') {
            exec(`start "" "${url}"`);
        }
    });
}

listen(PORT_START);
