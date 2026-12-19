import { useEffect, useState } from 'react';
import { offlineVideos, subscribeOffline } from './storage';

export function useOfflineVideos() {
  const [videos, setVideos] = useState(offlineVideos);
  useEffect(() => {
    const refresh = () => setVideos(offlineVideos());
    const unsubscribe = subscribeOffline(refresh);
    refresh();
    return unsubscribe;
  }, []);
  return videos;
}
