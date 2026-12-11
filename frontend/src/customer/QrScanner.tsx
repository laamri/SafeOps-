import { useEffect, useRef, useState } from 'react';
import jsQR from 'jsqr';

/**
 * Reads a QR code with the phone's camera (rear camera when there is one). Each decoded text is
 * given to onCode; scanning goes on until onCode returns true. The camera stops when the component
 * goes away. Needs a secure context (https, or localhost in development).
 */
export function QrScanner({ onCode }: { onCode: (text: string) => boolean }) {
  const video = useRef<HTMLVideoElement>(null);
  const accept = useRef(onCode);
  accept.current = onCode;
  const [failure, setFailure] = useState<string | null>(null);

  useEffect(() => {
    let stream: MediaStream | null = null;
    let frame = 0;
    let stopped = false;
    const canvas = document.createElement('canvas');
    const context = canvas.getContext('2d', { willReadFrequently: true });

    function scan() {
      if (stopped) return;
      const v = video.current;
      if (v && context && v.readyState >= v.HAVE_ENOUGH_DATA && v.videoWidth > 0) {
        // a smaller copy is enough to read a QR code, and much faster
        const scale = Math.min(1, 640 / Math.max(v.videoWidth, v.videoHeight));
        canvas.width = Math.round(v.videoWidth * scale);
        canvas.height = Math.round(v.videoHeight * scale);
        context.drawImage(v, 0, 0, canvas.width, canvas.height);
        const image = context.getImageData(0, 0, canvas.width, canvas.height);
        const found = jsQR(image.data, image.width, image.height, { inversionAttempts: 'dontInvert' });
        if (found?.data && accept.current(found.data)) return;
      }
      frame = requestAnimationFrame(scan);
    }

    if (!navigator.mediaDevices?.getUserMedia) {
      setFailure('Cet appareil ou ce navigateur ne permet pas d’utiliser la caméra ici.');
      return;
    }
    navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: 'environment' } }, audio: false })
      .then(media => {
        if (stopped) { media.getTracks().forEach(track => track.stop()); return; }
        stream = media;
        const v = video.current;
        if (!v) return;
        v.srcObject = media;
        void v.play().catch(() => undefined);
        frame = requestAnimationFrame(scan);
      })
      .catch((error: unknown) => {
        const name = error instanceof DOMException ? error.name : '';
        setFailure(name === 'NotAllowedError'
          ? 'L’accès à la caméra a été refusé. Autorisez-le dans votre navigateur, ou collez le lien ci-dessous.'
          : 'Aucune caméra disponible. Collez le lien du QR code ci-dessous.');
      });

    return () => {
      stopped = true;
      cancelAnimationFrame(frame);
      stream?.getTracks().forEach(track => track.stop());
    };
  }, []);

  if (failure) return <p role="alert" data-testid="scanner-failure">{failure}</p>;
  return <div className="qr-scanner" data-testid="qr-scanner">
    <video ref={video} muted playsInline aria-label="Image de la caméra" />
    <span className="qr-scanner-frame" aria-hidden="true" />
    <p>Placez le QR code de l’entrée dans le cadre.</p>
  </div>;
}
