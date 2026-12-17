// Runs before any script of a generated app. Takes away, or asks the owner for, what the response headers cannot settle alone.
(() => {
  'use strict';
  // Peer connections reach the network around the page policy and the request filter.
  for (const n of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel']) delete window[n];

  // Motion sensors are off by header until the owner agrees. This only notices that the app wants them; it is not the lock.
  const native = window.toliAsk;
  delete window.toliAsk;
  if (!native || document.featurePolicy.allowsFeature('accelerometer')) return;
  const ask = () => new Promise((done) => { native.onmessage = () => done('denied'); native.postMessage('sensors'); });
  let asked;
  const want = () => (asked = asked || ask());
  const MOTION = ['devicemotion', 'deviceorientation', 'deviceorientationabsolute'];
  const listen = EventTarget.prototype.addEventListener;
  EventTarget.prototype.addEventListener = function (type, ...rest) {
    if (MOTION.includes(type)) want();
    return listen.call(this, type, ...rest);
  };
  for (const type of MOTION) Object.defineProperty(window, 'on' + type, { configurable: true, get: () => null, set: () => { want(); } });
  for (const c of [window.DeviceMotionEvent, window.DeviceOrientationEvent]) if (c) c.requestPermission = want;
})();
