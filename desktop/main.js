const { app, BrowserWindow, ipcMain, shell } = require('electron');
const http = require('http');
const fs = require('fs');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const { WebSocketServer } = require('ws');

if (process.platform === 'win32') {
    app.setAppUserModelId('it.arco2121.cucuridu');
}

const wwwDir = fs.existsSync(path.join(__dirname, 'www'))
    ? path.join(__dirname, 'www')
    : path.resolve(__dirname, '../mobile/www');

const devIconPath = path.resolve(__dirname, '../mobile/assets/icon-only.png');
const appIcon = fs.existsSync(devIconPath) ? devIconPath : undefined;

let mainWindow = null;
let uiServer = null;
let httpServer = null;
let wsServer = null;
const clients = new Map();

const MIME_TYPES = {
    '.html': 'text/html; charset=utf-8',
    '.js': 'application/javascript; charset=utf-8',
    '.css': 'text/css; charset=utf-8',
    '.json': 'application/json; charset=utf-8',
    '.svg': 'image/svg+xml',
    '.png': 'image/png',
    '.jpg': 'image/jpeg',
    '.jpeg': 'image/jpeg',
    '.webp': 'image/webp',
    '.gif': 'image/gif',
    '.ico': 'image/x-icon',
    '.ttf': 'font/ttf',
    '.woff': 'font/woff',
    '.woff2': 'font/woff2',
    '.mp3': 'audio/mpeg',
    '.ogg': 'audio/ogg',
    '.wav': 'audio/wav'
};

const IGNORED_IFACE_PREFIXES = [
    'utun', 'awdl', 'llw', 'tun', 'wg', 'ppp',
    'docker', 'br-', 'virbr', 'vmnet', 'vbox', 'tailscale', 'zt'
];

function emitToRenderer(eventName, data) {
    if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.webContents.send('lan:event', { eventName, data });
    }
}

function handleStaticHttp(req, res) {
    const parsed = new URL(req.url || '/', 'http://localhost');
    let uri = decodeURIComponent(parsed.pathname);

    if (!uri || uri === '/' || uri === '/home' || uri === '/index') {
        uri = '/index.html';
    } else if (uri.startsWith('/partecipaStanza/')) {
        uri = '/partecipaStanzaProfile.html';
    } else if (uri === '/partecipaStanza' && parsed.searchParams.has('stanza')) {
        uri = '/partecipaStanzaProfile.html';
    } else if (!path.extname(uri)) {
        uri += '.html';
    }

    const safePath = path.normalize(uri).replace(/^(\.\.[/\\])+/, '');
    let filePath = path.join(wwwDir, safePath);

    if (!fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) {
        filePath = path.join(wwwDir, 'index.html');
    }

    fs.readFile(filePath, (err, content) => {
        if (err) {
            res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
            res.end('Not Found');
            return;
        }
        const ext = path.extname(filePath).toLowerCase();
        res.writeHead(200, {
            'Content-Type': MIME_TYPES[ext] || 'application/octet-stream',
            'Access-Control-Allow-Origin': '*'
        });
        res.end(content);
    });
}

function getNetworkInfoInternal(httpPort = 3000, wsPort = 3001) {
    const interfaces = os.networkInterfaces();
    let bestIp = null;
    let fallbackIp = null;
    let bestPriority = Number.MAX_SAFE_INTEGER;

    for (const [rawName, addrs] of Object.entries(interfaces)) {
        const name = rawName.toLowerCase();
        if (
            IGNORED_IFACE_PREFIXES.some((p) => name.startsWith(p)) ||
            name.includes('vethernet') ||
            name.includes('virtualbox') ||
            name.includes('vmware') ||
            name.includes('wsl') ||
            name.includes('hyper-v')
        ) {
            continue;
        }

        let priority = Number.MAX_SAFE_INTEGER;
        if (name.startsWith('bridge') || name.startsWith('ap') || name.includes('hotspot')) {
            priority = 0;
        } else if (
            name === 'en0' ||
            name.startsWith('wlan') ||
            name.startsWith('wlp') ||
            name.includes('wi-fi') ||
            name.includes('wireless')
        ) {
            priority = 1;
        } else if (
            name.startsWith('en') ||
            name.startsWith('eth') ||
            name.startsWith('enp') ||
            name.includes('ethernet')
        ) {
            priority = 2;
        }

        for (const info of addrs || []) {
            if (info.family !== 'IPv4' || info.internal) continue;
            if (info.address.startsWith('127.') || info.address.startsWith('169.254.')) continue;

            if (priority !== Number.MAX_SAFE_INTEGER) {
                if (priority < bestPriority) {
                    bestIp = info.address;
                    bestPriority = priority;
                }
            } else if (!fallbackIp) {
                fallbackIp = info.address;
            }
        }
    }

    const resolvedIp = bestIp || fallbackIp || '';
    const hasLanIp = Boolean(resolvedIp);
    const httpUrl = hasLanIp ? `http://${resolvedIp}:${httpPort}` : '';
    const wsUrl = hasLanIp ? `ws://${resolvedIp}:${wsPort}` : '';

    return {
        ip: resolvedIp,
        httpPort,
        wsPort,
        httpUrl,
        wsUrl,
        joinUrl: httpUrl,
        hasLanIp
    };
}

function stopLanServers() {
    if (wsServer) {
        try { wsServer.close(); } catch (_) {}
        wsServer = null;
    }
    clients.clear();

    if (httpServer) {
        try { httpServer.close(); } catch (_) {}
        httpServer = null;
    }
}

function startLanServers(httpPort, wsPort) {
    return new Promise((resolve, reject) => {
        stopLanServers();

        httpServer = http.createServer(handleStaticHttp);
        httpServer.on('error', reject);

        httpServer.listen(httpPort, '0.0.0.0', () => {
            try {
                wsServer = new WebSocketServer({ host: '0.0.0.0', port: wsPort });

                wsServer.on('connection', (ws) => {
                    const clientId = crypto.randomUUID();
                    clients.set(clientId, ws);
                    emitToRenderer('clientConnected', { clientId });

                    ws.on('message', (raw) => {
                        emitToRenderer('clientMessage', {
                            clientId,
                            payload: raw.toString('utf8')
                        });
                    });

                    ws.on('close', () => {
                        if (clients.delete(clientId)) {
                            emitToRenderer('clientDisconnected', { clientId });
                        }
                    });
                });

                wsServer.on('error', reject);
                resolve();
            } catch (err) {
                reject(err);
            }
        });
    });
}

ipcMain.handle('lan:start', async (_event, { httpPort = 3000, wsPort = 3001 }) => {
    await startLanServers(httpPort, wsPort);
    return { ...getNetworkInfoInternal(httpPort, wsPort), started: true };
});

ipcMain.handle('lan:stop', () => {
    stopLanServers();
    return { stopped: true };
});

ipcMain.handle('lan:getNetworkInfo', (_event, { httpPort = 3000, wsPort = 3001 }) => {
    return getNetworkInfoInternal(httpPort, wsPort);
});

ipcMain.handle('lan:sendToClient', (_event, { clientId, payload }) => {
    const ws = clients.get(clientId);
    if (ws && ws.readyState === 1 && typeof payload === 'string') {
        ws.send(payload);
    }
});

ipcMain.handle('lan:broadcast', (_event, { payload }) => {
    if (typeof payload !== 'string') return;
    for (const ws of clients.values()) {
        if (ws.readyState === 1) {
            ws.send(payload);
        }
    }
});

app.whenReady().then(async () => {
    if (process.platform === 'darwin' && appIcon && app.dock) {
        app.dock.setIcon(appIcon);
    }

    const uiPort = await new Promise((resolve, reject) => {
        uiServer = http.createServer(handleStaticHttp);
        uiServer.on('error', reject);
        uiServer.listen(0, '127.0.0.1', () => resolve(uiServer.address().port));
    });

    mainWindow = new BrowserWindow({
        width: 1150,
        height: 780,
        minWidth: 420,
        minHeight: 640,
        title: 'CucuRidu',
        icon: appIcon,
        webPreferences: {
            preload: path.join(__dirname, 'preload.js'),
            contextIsolation: true,
            nodeIntegration: false,
            devTools: false
        }
    });

    mainWindow.removeMenu();

    mainWindow.webContents.setWindowOpenHandler(({ url }) => {
        if (url.startsWith('http://') || url.startsWith('https://')) {
            shell.openExternal(url);
        }
        return { action: 'deny' };
    });

    await mainWindow.loadURL(`http://127.0.0.1:${uiPort}/index.html`);
});

app.on('before-quit', () => {
    stopLanServers();
    if (uiServer) {
        try { uiServer.close(); } catch (_) {}
    }
});

app.on('window-all-closed', () => {
    stopLanServers();
    app.quit();
});