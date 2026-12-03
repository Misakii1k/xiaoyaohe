import { Capacitor, registerPlugin } from '@capacitor/core';

interface MedboxImageSaverPlugin {
  saveImage(options: { base64: string; fileName: string }): Promise<{ saved: boolean; uri?: string }>;
  shareImage(options: { base64: string; fileName: string; title?: string }): Promise<{ shared: boolean }>;
}

const plugin = registerPlugin<MedboxImageSaverPlugin>('MedboxImageSaver');

/** 安卓 App 内才有原生图片落地能力；网页端继续走浏览器下载/系统分享。 */
export function nativeImageSaverAvailable(): boolean {
  return Capacitor.getPlatform() === 'android' && Capacitor.isNativePlatform();
}

function toBase64(dataUrlOrBase64: string): string {
  const comma = dataUrlOrBase64.indexOf(',');
  return dataUrlOrBase64.startsWith('data:') && comma >= 0
    ? dataUrlOrBase64.slice(comma + 1)
    : dataUrlOrBase64;
}

/** 写入系统相册（Pictures/小药盒）。返回 false 表示原生保存失败，由调用方决定兜底。 */
export async function saveRestockPngToGallery(
  dataUrlOrBase64: string,
  fileName: string,
): Promise<boolean> {
  if (!nativeImageSaverAvailable()) return false;
  try {
    const result = await plugin.saveImage({
      base64: toBase64(dataUrlOrBase64),
      fileName,
    });
    return Boolean(result?.saved);
  } catch {
    return false;
  }
}

/** 调起系统分享面板发送 PNG。返回 false 表示未成功拉起，由调用方兜底保存。 */
export async function shareRestockPngNatively(
  dataUrlOrBase64: string,
  fileName: string,
): Promise<boolean> {
  if (!nativeImageSaverAvailable()) return false;
  try {
    const result = await plugin.shareImage({
      base64: toBase64(dataUrlOrBase64),
      fileName,
      title: '小药盒·购药对账单',
    });
    return Boolean(result?.shared);
  } catch {
    return false;
  }
}
