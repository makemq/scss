import axios from 'axios'//前端自动识别IP
import { createApp } from 'vue'
import App from './App.vue'
import { setupAxiosInterceptors } from './utils/axiosInterceptor'
import './assets/main.css'
axios.defaults.baseURL = `${window.location.protocol}//${window.location.hostname}:8080`
setupAxiosInterceptors()
createApp(App).mount('#app')
//注册拦截器






