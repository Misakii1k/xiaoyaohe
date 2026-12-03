import { beforeEach, describe, expect, it, vi } from 'vitest';

const harness = vi.hoisted(() => ({
  native: true,
  saveImage: vi.fn(),
  shareImage: vi.fn(),
}));

vi.mock('@capacitor/core', () => ({
  Capacitor: {
    getPlatform: () => 'android',
    isNativePlatform: () => harness.native,
  },
  registerPlugin: () => ({
    saveImage: harness.saveImage,
    shareImage: harness.shareImage,
  }),
}));

import {
  nativeImageSaverAvailable,
  saveRestockPngToGallery,
  shareRestockPngNatively,
} from '../src/features/nativeImageSaver';

describe('nativeImageSaver', () => {
  beforeEach(() => {
    harness.native = true;
    harness.saveImage.mockReset();
    harness.shareImage.mockReset();
  });

  it('写入相册时去掉 dataURL 前缀，只把纯 base64 交给原生', async () => {
    harness.saveImage.mockResolvedValue({ saved: true, uri: 'content://media/1' });
    const ok = await saveRestockPngToGallery('data:image/png;base64,QUJD', '对账单.png');
    expect(ok).toBe(true);
    expect(harness.saveImage).toHaveBeenCalledWith({ base64: 'QUJD', fileName: '对账单.png' });
  });

  it('原生保存失败或非安卓环境时返回 false，交给调用方兜底', async () => {
    harness.saveImage.mockRejectedValue(new Error('boom'));
    expect(await saveRestockPngToGallery('QUJD', '对账单.png')).toBe(false);

    harness.native = false;
    expect(nativeImageSaverAvailable()).toBe(false);
    expect(await saveRestockPngToGallery('QUJD', '对账单.png')).toBe(false);
    expect(harness.saveImage).toHaveBeenCalledTimes(1);
  });

  it('原生分享成功返回 true，拉起失败返回 false', async () => {
    harness.shareImage.mockResolvedValue({ shared: true });
    expect(await shareRestockPngNatively('data:image/png;base64,QUJD', '对账单.png')).toBe(true);

    harness.shareImage.mockRejectedValue(new Error('no activity'));
    expect(await shareRestockPngNatively('QUJD', '对账单.png')).toBe(false);
  });
});
