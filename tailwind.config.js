/** Tailwind config — moved out of the inline Play-CDN script in index.html
    (bug #14: the Play CDN generated CSS at runtime over the network).
    Generated CSS is built by `npm run build:css` into www/tailwind.css
    (git-ignored; CI builds it before `cap sync`). */
/** @type {import('tailwindcss').Config} */
module.exports = {
  content: ['./www/index.html', './www/app.js'],
  darkMode: "class",
  theme: {
    extend: {
      colors: {
        "surface": "var(--mv-surface)", "surface-dim": "var(--mv-surface-dim)",
        "surface-bright": "var(--mv-surface-bright)",
        "surface-container-lowest": "var(--mv-surface-lowest)",
        "surface-container-low": "var(--mv-surface-low)",
        "surface-container": "var(--mv-surface-container)",
        "surface-container-high": "var(--mv-surface-high)",
        "surface-container-highest": "var(--mv-surface-highest)",
        "on-surface": "var(--mv-on-surface)", "on-surface-variant": "var(--mv-on-surface-variant)",
        "inverse-surface": "var(--mv-inverse-surface)", "inverse-on-surface": "var(--mv-inverse-on-surface)",
        "outline": "var(--mv-outline)", "outline-variant": "var(--mv-outline-variant)",
        "surface-tint": "var(--mv-surface-tint)",
        "primary": "var(--mv-primary)", "on-primary": "var(--mv-on-primary)",
        "primary-container": "var(--mv-primary-container)", "on-primary-container": "var(--mv-on-primary-container)",
        "inverse-primary": "var(--mv-inverse-primary)",
        "secondary": "var(--mv-secondary)", "on-secondary": "var(--mv-on-secondary)",
        "secondary-container": "var(--mv-secondary-container)", "on-secondary-container": "var(--mv-on-secondary-container)",
        "tertiary": "var(--mv-tertiary)", "on-tertiary": "var(--mv-on-tertiary)",
        "tertiary-container": "var(--mv-tertiary-container)", "on-tertiary-container": "var(--mv-on-tertiary-container)",
        "error": "var(--mv-error)", "on-error": "var(--mv-on-error)",
        "error-container": "var(--mv-error-container)", "on-error-container": "var(--mv-on-error-container)",
        "primary-fixed": "var(--mv-primary-fixed)", "primary-fixed-dim": "var(--mv-primary-fixed-dim)",
        "on-primary-fixed": "var(--mv-on-primary-fixed)", "on-primary-fixed-variant": "var(--mv-on-primary-fixed-variant)",
        "secondary-fixed": "var(--mv-secondary-fixed)", "secondary-fixed-dim": "var(--mv-secondary-fixed-dim)",
        "on-secondary-fixed": "var(--mv-on-secondary-fixed)", "on-secondary-fixed-variant": "var(--mv-on-secondary-fixed-variant)",
        "tertiary-fixed": "var(--mv-tertiary-fixed)", "tertiary-fixed-dim": "var(--mv-tertiary-fixed-dim)",
        "on-tertiary-fixed": "var(--mv-on-tertiary-fixed)", "on-tertiary-fixed-variant": "var(--mv-on-tertiary-fixed-variant)",
        "background": "var(--mv-background)", "on-background": "var(--mv-on-background)",
        "surface-variant": "var(--mv-surface-variant)"
      },
      borderRadius: { "DEFAULT": "0.25rem", "lg": "0.5rem", "xl": "0.75rem", "full": "9999px" },
      spacing: { "margin": "1.25rem", "space-xs": "0.25rem", "space-md": "0.75rem", "space-xl": "2rem", "space-sm": "0.5rem", "space-lg": "1.25rem", "gutter": "1rem" },
      fontFamily: {
        "display-lg": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"],
        "label-sm": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"],
        "label-lg": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"],
        "headline-lg-mobile": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"],
        "label-md": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"],
        "body-lg": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"],
        "headline-md": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"],
        "headline-lg": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"],
        "body-md": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"],
        "title-md": ["Vazirmatn", "Plus Jakarta Sans", "sans-serif"]
      },
      fontSize: {
        "display-lg": ["40px", { "lineHeight": "52px", "fontWeight": "700" }],
        "label-sm": ["10px", { "lineHeight": "14px", "fontWeight": "500" }],
        "label-lg": ["13px", { "lineHeight": "18px", "fontWeight": "600" }],
        "headline-lg-mobile": ["24px", { "lineHeight": "34px", "fontWeight": "600" }],
        "label-md": ["12px", { "lineHeight": "16px", "fontWeight": "500" }],
        "body-lg": ["16px", { "lineHeight": "26px", "fontWeight": "400" }],
        "headline-md": ["20px", { "lineHeight": "30px", "fontWeight": "600" }],
        "headline-lg": ["30px", { "lineHeight": "40px", "fontWeight": "700" }],
        "body-md": ["14px", { "lineHeight": "22px", "fontWeight": "400" }],
        "title-md": ["17px", { "lineHeight": "26px", "fontWeight": "600" }]
      }
    }
  }
};
