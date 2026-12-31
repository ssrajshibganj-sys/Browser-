interface FlowraLogoProps {
  size?: number;
  className?: string;
}

export function FlowraLogo({ size = 40, className = '' }: FlowraLogoProps) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 108 108"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      className={className}
      aria-label="Flowra logo"
    >
      <path
        fill="#010124"
        d="M24,6 L84,6 C94,6 102,14 102,24 L102,84 C102,94 94,102 84,102 L24,102 C14,102 6,94 6,84 L6,24 C6,14 14,6 24,6 Z"
      />
      <path
        stroke="#2E3A78"
        strokeWidth="2"
        d="M24,8 L84,8 C92.8,8 100,15.2 100,24 L100,84 C100,92.8 92.8,100 84,100 L24,100 C15.2,100 8,92.8 8,84 L8,24 C8,15.2 15.2,8 24,8 Z"
      />
      <path
        stroke="#38BDF8"
        strokeWidth="4.5"
        strokeLinecap="round"
        d="M54,18 A36,36 0 1,1 22,70"
      />
      <path
        stroke="#818CF8"
        strokeWidth="4.5"
        strokeLinecap="round"
        d="M24,38 A36,36 0 0,1 84,70"
      />
      <path
        fill="#FFFFFF"
        d="M37,32 L73,32 C75.2,32 77,33.8 77,36 L77,40 C77,42.2 75.2,44 73,44 L49,44 L49,51 L66,51 C68.2,51 70,52.8 70,55 L70,58 C70,60.2 68.2,62 66,62 L49,62 L49,75 C49,77.2 47.2,79 45,79 L41,79 C38.8,79 37,77.2 37,75 Z"
      />
      <path
        fill="#22D3EE"
        d="M73,65 L75.6,70.4 L81,73 L75.6,75.6 L73,81 L70.4,75.6 L65,73 L70.4,70.4 Z"
      />
    </svg>
  );
}
