const { contextBridge, ipcRenderer } = require('electron');

const listeners = new Map();

ipcRenderer.on('lan:event', (_event, { eventName, data }) => {
    const callbacks = listeners.get(eventName);
    if (!callbacks) return;
    for (const cb of callbacks) {
        cb(data);
    }
});

const lanServerBridge = {
    start: (options) => ipcRenderer.invoke('lan:start', options || {}),
    stop: () => ipcRenderer.invoke('lan:stop'),
    getNetworkInfo: (options) => ipcRenderer.invoke('lan:getNetworkInfo', options || {}),
    sendToClient: (options) => ipcRenderer.invoke('lan:sendToClient', options || {}),
    broadcast: (options) => ipcRenderer.invoke('lan:broadcast', options || {}),
    addListener: async (eventName, callback) => {
        if (!listeners.has(eventName)) {
            listeners.set(eventName, new Set());
        }
        listeners.get(eventName).add(callback);

        return {
            remove: async () => {
                const set = listeners.get(eventName);
                if (set) set.delete(callback);
            }
        };
    },
    removeAllListeners: async () => {
        listeners.clear();
    }
};

contextBridge.exposeInMainWorld('CapacitorCustomPlatform', {
    name: 'electron',
    plugins: {
        LanServer: lanServerBridge
    }
});

contextBridge.exposeInMainWorld('Capacitor', {
    platform: 'electron',
    isNative: true,
    isNativePlatform: () => true,
    getPlatform: () => 'electron',
    isPluginAvailable: (name) => name === 'LanServer',
    registerPlugin: (name) => (name === 'LanServer' ? lanServerBridge : {}),
    Plugins: {
        LanServer: lanServerBridge
    }
});