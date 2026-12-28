"nodejs";
const { defineConfig } = require('@vue/cli-service')
const path = require('path')

module.exports = defineConfig({
  transpileDependencies: true,
  publicPath: './',
  productionSourceMap: false,
  outputDir: path.resolve(__dirname, 'dist/web'),
})
