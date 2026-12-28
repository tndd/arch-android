// 専用エミュレーターのデバッグ版で、プロセス終了・上書き更新をまたぐ保存を確認する。
import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { setTimeout as wait } from 'node:timers/promises'
import assert from 'node:assert/strict'

const adb = (...args) => execFileSync('adb', args, { encoding: 'utf8' }).trim()
const pkg = 'ai.muse.archproto'
const url = 'https://cookie-test.invalid/'
const apk = process.argv[2]
assert.match(process.env.ANDROID_SERIAL ?? '', /^emulator-\d+$/)
assert.ok(apk, '更新先 APK を指定してください')

async function cookie(method, params) {
    adb('shell', 'am', 'start', '-W', '-n', pkg + '/.MainActivity')
    await wait(2000)
    const pid = adb('shell', 'pidof', pkg)
    const port = adb('forward', 'tcp:0', 'localabstract:webview_devtools_remote_' + pid)
    let socket
    try {
        const response = await fetch('http://127.0.0.1:' + port + '/json/list')
        const page = (await response.json()).find(target => target.type === 'page')
        assert.ok(page, 'WebView が見つかりません')
        socket = new WebSocket(page.webSocketDebuggerUrl)
        return await new Promise((resolve, reject) => {
            const timer = setTimeout(() => reject(new Error('WebView 応答なし')), 5000)
            socket.onopen = () => socket.send(JSON.stringify({ id: 1, method, params }))
            socket.onerror = () => reject(new Error('WebView 接続失敗'))
            socket.onmessage = ({ data }) => {
                const reply = JSON.parse(data)
                if (reply.id !== 1) return
                clearTimeout(timer)
                if (reply.error) reject(new Error(reply.error.message))
                else resolve(reply.result)
            }
        })
    } finally {
        socket?.close()
        adb('forward', '--remove', 'tcp:' + port)
    }
}

function versionCode() {
    return Number(adb("shell", "dumpsys", "package", pkg).match(/versionCode=([0-9]+)/)?.[1])
}

const before = versionCode()
for (const action of ['強制停止', '上書き更新']) {
    const value = randomUUID()
    const name = 'arch_test'
    const result = await cookie('Network.setCookie', {
        url, name, value, secure: true, expires: Math.floor(Date.now() / 1000) + 600,
    })
    assert.ok(result.success)
    adb('shell', 'input', 'keyevent', 'HOME')
    await wait(2000)
    if (action === '強制停止') adb('shell', 'am', 'force-stop', pkg)
    else {
        assert.match(adb('install', '-r', apk), /Success/)
        assert.ok(versionCode() > before, '版番号の大きい APK が必要です')
    }
    const { cookies } = await cookie('Network.getCookies', { urls: [url] })
    assert.ok(cookies.some(c => c.name === name && c.value === value), action + '後に Cookie が消失')
    console.log(action + '後の Cookie 保持を確認')
}
