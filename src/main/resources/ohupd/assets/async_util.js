// 异步请求工具：替代 webui/assets/app.js 中基于同步 XMLHttpRequest 的 synchronousPostRequest，
// 避免请求期间阻塞浏览器主线程。
// 返回 Promise：HTTP 200 时 resolve 响应文本，否则 resolve null（与原同步函数语义一致）。
window.ohupdRequest = function (url, data, type, method) {
    type = type || "application/x-www-form-urlencoded";
    method = method || "POST";
    return new Promise(function (resolve) {
        var xhr = new XMLHttpRequest();
        xhr.open(method, url, true); // 异步请求
        if (type) xhr.setRequestHeader("Content-Type", type);
        xhr.onload = function () {
            if (xhr.status === 200) {
                console.log("响应数据:", xhr.responseText);
                resolve(xhr.responseText);
            } else {
                console.error("请求失败，状态码:", xhr.status);
                resolve(null);
            }
        };
        xhr.onerror = function () {
            console.error("请求失败（网络错误）:", url);
            resolve(null);
        };
        if (method === "POST") {
            xhr.send(data == null ? "" : data.toString());
        } else {
            xhr.send();
        }
    });
};
