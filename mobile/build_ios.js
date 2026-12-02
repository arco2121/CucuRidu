const { execSync } = require('child_process');
const fs = require('fs');
const path = require('path');

const rootDir = path.resolve(__dirname, '..');
const mobileDir = __dirname;
const outDir = path.join(mobileDir, 'out');

function run(cmd, cwd = mobileDir) {
    execSync(cmd, { cwd, stdio: 'inherit' });
}

run('node build_mobile.js', rootDir);
run('npx cap sync ios', mobileDir);

if (process.platform !== 'darwin') {
    console.log('Sincronizzazione iOS completata in mobile/ios/App/App/public.');
    console.log('Compilazione .ipa/.dmg saltata: richiede macOS (usa GitHub Actions in mode=debug).');
    process.exit(0);
}

fs.mkdirSync(outDir, { recursive: true });
fs.mkdirSync(path.join(mobileDir, 'build', 'ios', 'Payload'), { recursive: true });
fs.mkdirSync(path.join(mobileDir, 'build', 'macos'), { recursive: true });

run(
    'xcodebuild -workspace ios/App/App.xcworkspace -scheme App -configuration Release -sdk iphoneos -archivePath build/CucuRidu-iOS.xcarchive archive CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY=""',
    mobileDir
);
fs.cpSync(
    path.join(mobileDir, 'build', 'CucuRidu-iOS.xcarchive', 'Products', 'Applications', 'App.app'),
    path.join(mobileDir, 'build', 'ios', 'Payload', 'CucuRidu.app'),
    { recursive: true }
);
run('zip -r ../../out/CucuRidu-iOS.ipa Payload', path.join(mobileDir, 'build', 'ios'));

run(
    'xcodebuild -workspace ios/App/App.xcworkspace -scheme App -configuration Release -destination "generic/platform=macOS,variant=Mac Catalyst" -archivePath build/CucuRidu-macOS.xcarchive archive CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY=""',
    mobileDir
);
fs.cpSync(
    path.join(mobileDir, 'build', 'CucuRidu-macOS.xcarchive', 'Products', 'Applications', 'App.app'),
    path.join(mobileDir, 'build', 'macos', 'CucuRidu.app'),
    { recursive: true }
);
run('hdiutil create -volname "CucuRidu" -srcfolder build/macos/CucuRidu.app -ov -format UDZO out/CucuRidu-macOS.dmg', mobileDir);