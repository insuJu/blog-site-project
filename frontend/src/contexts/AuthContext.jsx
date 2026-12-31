import { createContext, useContext, useState, useEffect } from 'react';
import { login as apiLogin, logout as apiLogout, getCurrentUser } from '../features/auth/api/authApi';
import { onSignedOut } from '../api/session';

const AuthContext = createContext(null);

export const AuthProvider = ({ children }) => {
  const [user, setUser] = useState(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let active = true;
    const unsubscribe = onSignedOut(() => {
      active = false;
      setUser(null);
      setLoading(false);
    });

    const loadUser = async () => {
      try {
        const response = await getCurrentUser();
        if (!active) return;
        if (response.data?.data) {
          setUser(response.data.data);
        } else {
          setUser(null);
        }
      } catch {
        if (active) setUser(null);
      } finally {
        if (active) setLoading(false);
      }
    };

    loadUser();
    return () => {
      active = false;
      unsubscribe();
    };
  }, []);

  const login = async (credentials) => {
    const response = await apiLogin(credentials);
    const userResponse = await getCurrentUser();
    if (userResponse.data?.data) {
      setUser(userResponse.data.data);
    }
    return response;
  };

  const logout = async () => {
    await apiLogout();
    setUser(null);
  };

  const updateUser = (userData) => {
    setUser(userData);
  };

  const value = {
    user,
    loading,
    login,
    logout,
    updateUser,
    isAuthenticated: !!user,
  };

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
};

export const useAuth = () => {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error('useAuth must be used within an AuthProvider');
  }
  return context;
};
