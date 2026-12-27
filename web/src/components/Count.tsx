import { motion, useReducedMotion, useSpring, useTransform } from 'motion/react';
import { useEffect } from 'react';

const whole = (value: number) => Math.round(value).toLocaleString('en');

/** A number that runs to its new value instead of jumping. */
export function Count({ value, format = whole }: { value: number; format?: (value: number) => string }) {
  const still = useReducedMotion();
  const spring = useSpring(value, { visualDuration: 0.4, bounce: 0 });
  const text = useTransform(spring, format);
  useEffect(() => {
    if (still) spring.jump(value);
    else spring.set(value);
  }, [spring, still, value]);
  return <motion.span className="count">{text}</motion.span>;
}
