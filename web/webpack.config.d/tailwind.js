// Runs Tailwind v4 (PostCSS plugin) on tailwind.css before the css-loader/style-loader
// rule that the Kotlin Gradle plugin adds via cssSupport.
;(function () {
    config.module.rules.push({
        test: /tailwind\.css$/,
        use: [{
            loader: "postcss-loader",
            options: { postcssOptions: { plugins: [["@tailwindcss/postcss", {}]] } }
        }]
    });
})();
