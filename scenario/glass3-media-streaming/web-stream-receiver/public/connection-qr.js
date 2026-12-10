/** The QR payload and WebSocket client use the exact same receiver address. */
export function connectionQrSource(signalingUrl) {
  const hostname = new URL(signalingUrl).hostname.replace(/\.$/, '');
  if (
    hostname === 'localhost' || hostname.endsWith('.localhost') ||
    hostname === '0.0.0.0' || hostname === '[::1]' || hostname === '[::]' ||
    /^127(?:\.\d{1,3}){3}$/.test(hostname)
  ) {
    return null;
  }
  return `/connection-qr.png?url=${encodeURIComponent(signalingUrl)}`;
}
