/** PWA support of the ESS shell (SAAS-P2C-12): display mode, service worker, install prompt, online state, Web Push. */
export { CLIENT_HEADER, clientHeaders, isStandalone } from './display';
export { isOnline, useOnline } from './online';
export { captureInstallPrompt, installState, promptInstall, resetInstallPromptForTests, useInstallState, type BeforeInstallPromptEvent, type InstallState } from './install';
export { registerServiceWorker } from './register';
export {
  base64UrlToBytes,
  currentSubscription,
  rememberedPushDevice,
  rememberPushDevice,
  subscribeWebPush,
  unsubscribeWebPush,
  webPushSupported,
  type SubscribeResult,
} from './push';
