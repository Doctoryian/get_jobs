"use client";

import "./globals.css";
import "./workspace/workspace.css";
import "./workspace/journey.css";
import Sidebar from "./components/Sidebar";
import ContentArea from "./components/ContentArea";
import { ThemeProvider } from "next-themes";

export default function RootLayout({
  children,
}: Readonly<{
  children: React.ReactNode;
}>) {
  return (
    <html lang="zh-CN" suppressHydrationWarning>
      <head>
        <title>Get Job · 个人求职工作台</title>
        <meta name="description" content="在本机筛选岗位、整理简历并跟进投递。" />
        <link
          rel="icon"
          href="data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 32 32'><rect width='32' height='32' rx='9' fill='%23794cdf'/><path d='M16 3Q18 14 29 16Q18 18 16 29Q14 18 3 16Q14 14 16 3' fill='white'/></svg>"
          type="image/svg+xml"
        />
      </head>
      <body suppressHydrationWarning>
        <ThemeProvider
          attribute="class"
          defaultTheme="light"
          enableSystem={false}
        >
          <div className="app-shell flex min-h-dvh flex-col md:flex-row">
            <Sidebar />
            <ContentArea>
              {children}
            </ContentArea>
          </div>
        </ThemeProvider>
      </body>
    </html>
  );
}
