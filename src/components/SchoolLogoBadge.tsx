import React, { useEffect, useMemo, useState } from 'react';
import {
  buildUniversityCrestSvg,
  getUniversityById,
} from '../data/kenyanUniversities';
import {
  getSchoolLogoDataUrl,
  SCHOOL_LOGOS_UPDATED_EVENT,
} from '../utils/schoolLogos';

interface SchoolLogoBadgeProps {
  universityId: string;
  universityName?: string;
  size?: number;
  className?: string;
}

export const SchoolLogoBadge: React.FC<SchoolLogoBadgeProps> = ({
  universityId,
  universityName = '',
  size = 38,
  className = '',
}) => {
  const [revision, setRevision] = useState(0);

  useEffect(() => {
    const handler = () => setRevision((r) => r + 1);
    window.addEventListener(SCHOOL_LOGOS_UPDATED_EVENT, handler);
    window.addEventListener('storage', handler);
    return () => {
      window.removeEventListener(SCHOOL_LOGOS_UPDATED_EVENT, handler);
      window.removeEventListener('storage', handler);
    };
  }, []);

  const customLogo = useMemo(
    () => getSchoolLogoDataUrl(universityId, universityName),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [universityId, universityName, revision]
  );

  const fallbackSvg = useMemo(
    () => buildUniversityCrestSvg(getUniversityById(universityId), size),
    [universityId, size]
  );

  if (customLogo) {
    return (
      <div
        className={`shrink-0 rounded-lg overflow-hidden bg-white border border-slate-200 flex items-center justify-center ${className}`}
        style={{ width: size, height: size }}
      >
        <img
          src={customLogo}
          alt={universityName || 'School Logo'}
          className="w-full h-full object-contain"
        />
      </div>
    );
  }

  return (
    <div
      className={`shrink-0 flex items-center justify-center ${className}`}
      style={{ width: size, height: size }}
      dangerouslySetInnerHTML={{ __html: fallbackSvg }}
    />
  );
};
