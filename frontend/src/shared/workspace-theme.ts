import type { CSSProperties } from 'react';

export function workspaceTheme(color?: string) {
  if (!color || !/^#[0-9a-f]{6}$/i.test(color)) return {};
  const channel = (offset: number) => {
    const value = Number.parseInt(color.slice(offset, offset + 2), 16) / 255;
    return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
  };
  const luminance = channel(1) * 0.2126 + channel(3) * 0.7152 + channel(5) * 0.0722;
  return {
    'data-workspace-theme': '',
    style: { '--workspace-accent': color, '--workspace-on-accent': luminance > 0.179 ? '#000' : '#fff' } as CSSProperties,
  };
}
