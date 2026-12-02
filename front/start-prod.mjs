import { spawn } from 'child_process';
import path from 'path';
import { fileURLToPath } from 'url';
import { createRequire } from 'module';

// 预览 Next 静态导出的 out；完整管理页面由 Java 同源托管。

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const require = createRequire(import.meta.url);

const configPath = path.join(__dirname, 'server.config.js');
delete require.cache[require.resolve(configPath)];
const config = require(configPath);

// 获取生产环境配置
const port = config.production?.port || config.port || 8080;
const hostname = config.production?.hostname || '127.0.0.1';

console.info('仅预览离线工作台。渠道和设置请使用 Java 后端提供的同源页面。');
const serveProcess = spawn('npx', ['serve', '-l', `tcp://${hostname}:${port}`, 'out'], {
  stdio: 'inherit',
  shell: true,
  env: {
    ...process.env,
    HOSTNAME: hostname,
  }
});

serveProcess.on('error', (error) => {
  console.error('启动静态服务失败:', error);
  process.exit(1);
});

serveProcess.on('close', (code) => {
  console.log(`静态服务退出，代码: ${code}`);
  process.exit(code);
});
