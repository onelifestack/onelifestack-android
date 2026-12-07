/* My Digital Well Being site: small progressive enhancements. Every page is complete without this file. */
(() => {
  const d = document, root = d.documentElement;
  const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
  root.classList.add("js");
  if (!calm) root.classList.add("motion");
  const $$ = (s, r = d) => [...r.querySelectorAll(s)];

  // Scroll reveal, only when motion is welcome. It only shifts things a little (site.css): nothing is ever hidden, so a
  // render that never scrolls still shows every section. What is already on screen is left alone, so it never jumps.
  if (!calm && "IntersectionObserver" in window) {
    const io = new IntersectionObserver((es) => es.forEach((e) => { if (e.isIntersecting) { e.target.classList.add("in"); io.unobserve(e.target); } }), { threshold: 0.12, rootMargin: "0px 0px -6% 0px" });
    $$(".section-head, .tile, .panel, details, .gallery figure, .steps li, .article h2").filter((el) => el.getBoundingClientRect().top > innerHeight).forEach((el) => {
      el.style.setProperty("--i", Math.min([...el.parentElement.children].indexOf(el), 6));
      el.classList.add("reveal");
      io.observe(el);
    });
  }
})();
