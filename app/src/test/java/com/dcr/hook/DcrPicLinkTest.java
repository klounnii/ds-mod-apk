package com.dcr.hook;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DcrPicLinkTest {
    @Test
    public void findsLinkInText() {
        assertEquals("https://i.imgur.com/a.png", DcrPicLink.find("смотри https://i.imgur.com/a.png круто"));
        assertNull(DcrPicLink.find("просто текст"));
        assertNull(DcrPicLink.find(null));
    }

    @Test
    public void cleansLinks() {
        assertEquals("https://a.b/c.png", DcrPicLink.clean(" http://a.b/c.png#x "));
        assertEquals("https://i.imgur.com/a.png", DcrPicLink.clean("i.imgur.com/a.png"));
        assertEquals("https://x.y/p.jpg?a=1", DcrPicLink.clean("https://www.google.com/imgres?q=cat&imgurl=https%3A%2F%2Fx.y%2Fp.jpg%3Fa%3D1&w=5"));
        assertEquals("https://x.y/p.jpg", DcrPicLink.clean("https://yandex.ru/images/search?pos=1&img_url=http%3A%2F%2Fx.y%2Fp.jpg&rpt=simage"));
        assertEquals("", DcrPicLink.clean(null));
        assertEquals("чепуха", DcrPicLink.clean("чепуха"));
    }

    @Test
    public void discordAttachmentKeepsOnlySignature() {
        String hm = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String u = DcrPicLink.clean("https://media.discordapp.net/attachments/1112223334445556667/1112223334445556668/IMG_2024.jpg?ex=66aa&is=66bb&hm="
                + hm + "&=&format=webp&quality=lossless&width=900&height=1200");
        assertEquals("https://cdn.discordapp.com/attachments/1112223334445556667/1112223334445556668/IMG_2024.jpg?ex=66aa&is=66bb&hm=" + hm, u);
        assertTrue(u.length() <= 256);
    }

    @Test
    public void takesPageCover() {
        String page = "<html><head><meta charset=utf-8><meta content='/img/cover.jpg?a=1&amp;b=2' property='og:image'></head>";
        assertEquals("https://site.ru/img/cover.jpg?a=1&b=2", DcrPicLink.cover(page, "https://site.ru/page/1"));
        assertEquals("https://cdn.x/y.png", DcrPicLink.cover("<META name=\"twitter:image\" content=\"https://cdn.x/y.png\"/>", "https://a.b/"));
        assertNull(DcrPicLink.cover("<html><body>нет</body></html>", "https://a.b/"));
    }
}
