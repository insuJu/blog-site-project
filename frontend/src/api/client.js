import axios from "axios";
import { currentRevision, publishSession, refreshSession } from "./session";

const options = {
  baseURL: `${import.meta.env.VITE_API_BASE_URL}/api`,
  withCredentials: true,
};
const client = axios.create(options);
// 갱신 API에는 재시도 인터셉터를 적용하지 않는다.
const auth = axios.create({ ...options, timeout: 10000 });

client.interceptors.request.use((config) => {
  config.sessionRevision = currentRevision();
  return config;
});

client.interceptors.response.use(
  (response) => {
    if (response.config.url === "/auth/logout") publishSession("logout");
    if (response.config.url === "/auth/login") publishSession("login");
    return response;
  },
  async (error) => {
    const { config, response } = error;
    if (!config || config._retry || response?.status !== 401 ||
        response.data?.code !== "AUTH003" || config.url === "/auth/login" ||
        config.url === "/auth/refresh") {
      throw error;
    }

    config._retry = true;
    await refreshSession(auth, config.sessionRevision);
    return client(config);
  }
);

export default client;
