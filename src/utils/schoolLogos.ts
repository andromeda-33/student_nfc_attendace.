const KEY_SCHOOL_LOGOS = 'tapattend_school_logos_v1';
export const SCHOOL_LOGOS_UPDATED_EVENT = 'tapattend-logos-updated';
const MAX_LOGO_DIM = 256;

export function resolveSchoolLogoKey(
  universityId: string,
  universityName = ''
): string {
  const cleanId = (universityId || '').trim().toLowerCase();
  if (cleanId && cleanId !== 'custom') {
    return cleanId.replace(/[^a-z0-9_-]/g, '_');
  }
  const cleanName = (universityName || '')
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '_')
    .replace(/^_|_$/g, '');
  return `custom_${cleanName || 'custom'}`;
}

function readLogoMap(): Record<string, string> {
  try {
    const raw = localStorage.getItem(KEY_SCHOOL_LOGOS);
    if (!raw) return {};
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? parsed : {};
  } catch {
    return {};
  }
}

function writeLogoMap(map: Record<string, string>): void {
  localStorage.setItem(KEY_SCHOOL_LOGOS, JSON.stringify(map));
  window.dispatchEvent(new CustomEvent(SCHOOL_LOGOS_UPDATED_EVENT));
}

export function getSchoolLogoDataUrl(
  universityId: string,
  universityName = ''
): string | null {
  const key = resolveSchoolLogoKey(universityId, universityName);
  const map = readLogoMap();
  return map[key] || null;
}

export function hasCustomSchoolLogo(
  universityId: string,
  universityName = ''
): boolean {
  return Boolean(getSchoolLogoDataUrl(universityId, universityName));
}

export function removeSchoolLogo(
  universityId: string,
  universityName = ''
): void {
  const key = resolveSchoolLogoKey(universityId, universityName);
  const map = readLogoMap();
  if (key in map) {
    delete map[key];
    writeLogoMap(map);
  }
}

export async function saveSchoolLogoFromFile(
  file: File,
  universityId: string,
  universityName = ''
): Promise<string> {
  const rawDataUrl = await new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      if (typeof reader.result === 'string') {
        resolve(reader.result);
      } else {
        reject(new Error('Could not read selected image file.'));
      }
    };
    reader.onerror = () => reject(new Error('Failed to read image file.'));
    reader.readAsDataURL(file);
  });

  const resizedDataUrl = await new Promise<string>((resolve, reject) => {
    const img = new Image();
    img.onload = () => {
      const maxSide = Math.max(img.width, img.height) || 1;
      const scale = maxSide > MAX_LOGO_DIM ? MAX_LOGO_DIM / maxSide : 1;
      const targetW = Math.max(1, Math.round(img.width * scale));
      const targetH = Math.max(1, Math.round(img.height * scale));

      const canvas = document.createElement('canvas');
      canvas.width = targetW;
      canvas.height = targetH;
      const ctx = canvas.getContext('2d');
      if (!ctx) {
        resolve(rawDataUrl);
        return;
      }
      ctx.clearRect(0, 0, targetW, targetH);
      ctx.drawImage(img, 0, 0, targetW, targetH);
      resolve(canvas.toDataURL('image/png'));
    };
    img.onerror = () => reject(new Error('Invalid or unsupported image file.'));
    img.src = rawDataUrl;
  });

  const key = resolveSchoolLogoKey(universityId, universityName);
  const map = readLogoMap();
  map[key] = resizedDataUrl;
  writeLogoMap(map);
  return resizedDataUrl;
}
